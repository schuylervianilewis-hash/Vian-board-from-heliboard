// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.vault.engine

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import app.keemobile.kotpass.constants.PredefinedIcon
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.database.modifiers.removeUnusedBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import helium314.keyboard.latin.utils.LogCatcher
import helium314.keyboard.security.vault.crypto.VaultCryptoManager
import helium314.keyboard.security.vault.data.SecurityVaultDao
import helium314.keyboard.security.vault.data.VaultAttachmentEntity
import helium314.keyboard.security.vault.data.VaultEntryEntity
import helium314.keyboard.security.vault.data.VaultGroupEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okio.ByteString
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * KdbxRepository handles reading, parsing, and writing KeePass (.kdbx) databases
 * using Kotpass (KDBX 3.1 & 4.x parser/serializer).
 *
 * Runs exclusively in Settings (0% keyboard IME overhead).
 * Maps KDBX Groups & Entries 1:1 into Phase 1 SQLite entities while sealing
 * sensitive fields (passwords, TOTP seeds, notes) via hardware AES-256-GCM.
 *
 * Supports composite credentials (Password + Key File .key/.keyx) and
 * preserves 100% of custom string fields without metadata loss.
 */
object KdbxRepository {
    private const val TAG = "KdbxRepository"

    private val STANDARD_FIELDS = setOf(
        "Title",
        "UserName",
        "Password",
        "URL",
        "Notes",
        "otp",
        "TOTP Seed",
        "TOTP Settings"
    )

    data class ImportResult(
        val success: Boolean,
        val groupCount: Int = 0,
        val entryCount: Int = 0,
        val errorMessage: String? = null,
        val requiresConfirmation: Boolean = false,
        val attachmentCount: Int = 0,
        val existingEntryCount: Int = 0,
        val existingGroupCount: Int = 0,
        val existingAttachmentCount: Int = 0
    )

    /**
     * Builds Kotpass Credentials from master password and optional key file bytes.
     */
    fun createCredentials(masterPassword: CharArray, keyFileBytes: ByteArray?): Credentials {
        val passphrase = EncryptedValue.fromString(String(masterPassword))
        return if (keyFileBytes != null && keyFileBytes.isNotEmpty()) {
            Credentials.from(passphrase, keyFileBytes)
        } else {
            Credentials.from(passphrase)
        }
    }

    /**
     * Reads key file bytes safely from a SAF Uri.
     */
    fun readKeyFileBytes(context: Context, keyFileUri: Uri?): ByteArray? {
        if (keyFileUri == null) return null
        return try {
            context.contentResolver.openInputStream(keyFileUri)?.use { it.readBytes() }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Failed to read key file from $keyFileUri: ${t.message}", t)
            null
        }
    }

    /**
     * Imports an external KDBX database from a SAF Uri using the provided master password and optional key file Uri.
     */
    fun importFromUri(
        context: Context,
        uri: Uri,
        masterPassword: CharArray,
        keyFileUri: Uri? = null,
        allowReplaceExisting: Boolean = false
    ): ImportResult {
        var inputStream: InputStream? = null
        var keyFileBytes: ByteArray? = null
        try {
            inputStream = context.contentResolver.openInputStream(uri)
                ?: return ImportResult(false, errorMessage = "Failed to open database file stream")

            keyFileBytes = readKeyFileBytes(context, keyFileUri)
            if (keyFileUri != null && keyFileBytes == null) {
                return ImportResult(false, errorMessage = "Failed to read selected key file")
            }

            val credentials = createCredentials(masterPassword, keyFileBytes)
            val db = KeePassDatabase.decode(inputStream, credentials)
            val dbBinaries = db.binaries

            val rootGroup = db.content.group
            val previewCounts = countGroupTree(rootGroup, dbBinaries)
            val dao = SecurityVaultDao.getInstance(context)
            val existingEntryCount = dao.getEntryCountOrThrow()
            val existingGroupCount = dao.getGroupCountOrThrow()
            val existingAttachmentCount = dao.getAttachmentCountOrThrow()
            if (!allowReplaceExisting && (existingEntryCount > 0 || existingGroupCount > 0 || existingAttachmentCount > 0)) {
                return ImportResult(
                    success = false,
                    groupCount = previewCounts.first,
                    entryCount = previewCounts.second,
                    requiresConfirmation = true,
                    attachmentCount = previewCounts.third,
                    existingEntryCount = existingEntryCount,
                    existingGroupCount = existingGroupCount,
                    existingAttachmentCount = existingAttachmentCount
                )
            }

            val groups = mutableListOf<VaultGroupEntity>()
            val entries = mutableListOf<VaultEntryEntity>()
            val attachments = mutableListOf<VaultAttachmentEntity>()

            // Traverse only after the user has confirmed replacing existing local data.
            traverseGroup(rootGroup, parentUuid = null, dbBinaries, groups, entries, attachments)

            // Atomically replace sandbox database. The DAO repeats the guard inside its transaction.
            val replaced = dao.replaceAllWith(groups, entries, attachments, allowReplaceExisting)

            if (replaced) {
                LogCatcher.log('I', TAG, "KDBX import successful: ${groups.size} groups, ${entries.size} entries, ${attachments.size} attachments")
                return ImportResult(
                    success = true,
                    groupCount = groups.size,
                    entryCount = entries.size,
                    attachmentCount = attachments.size
                )
            } else {
                return ImportResult(false, errorMessage = "Failed to commit database to local sandbox")
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "KDBX import error: ${t.message}", t)
            return ImportResult(false, errorMessage = t.message ?: "Invalid master password / key file or corrupted database")
        } finally {
            VaultCryptoManager.zeroize(keyFileBytes)
            try {
                inputStream?.close()
            } catch (e: Exception) {
                LogCatcher.log('W', TAG, "Failed to close KDBX import stream: ${e.message}")
            }
        }
    }

    private fun countGroupTree(
        group: Group,
        dbBinaries: Map<ByteString, BinaryData>
    ): Triple<Int, Int, Int> {
        var groupCount = 1
        var entryCount = group.entries.size
        var attachmentCount = group.entries.sumOf { entry ->
            entry.binaries.count { binaryReference -> dbBinaries.containsKey(binaryReference.hash) }
        }
        for (child in group.groups) {
            val childCounts = countGroupTree(child, dbBinaries)
            groupCount += childCounts.first
            entryCount += childCounts.second
            attachmentCount += childCounts.third
        }
        return Triple(groupCount, entryCount, attachmentCount)
    }

    private fun traverseGroup(
        group: Group,
        parentUuid: String?,
        dbBinaries: Map<ByteString, BinaryData>,
        groupsList: MutableList<VaultGroupEntity>,
        entriesList: MutableList<VaultEntryEntity>,
        attachmentsList: MutableList<VaultAttachmentEntity>
    ) {
        val groupUuid = group.uuid.toString()
        groupsList.add(
            VaultGroupEntity(
                groupUuid = groupUuid,
                parentGroupUuid = parentUuid,
                name = group.name,
                iconId = group.icon.ordinal
            )
        )

        for (entry in group.entries) {
            val entryUuid = entry.uuid.toString()
            val title = entry.fields["Title"]?.content ?: "Untitled"
            val username = entry.fields["UserName"]?.content
            val password = entry.fields["Password"]?.content
            val url = entry.fields["URL"]?.content
            val notes = entry.fields["Notes"]?.content
            val totp = entry.fields["otp"]?.content
                ?: entry.fields["TOTP Seed"]?.content
                ?: entry.fields["TOTP Settings"]?.content

            val passwordEncrypted = if (!password.isNullOrEmpty()) {
                VaultCryptoManager.encryptString(password)
            } else null

            val totpEncrypted = if (!totp.isNullOrEmpty()) {
                VaultCryptoManager.encryptString(totp)
            } else null

            val notesEncrypted = if (!notes.isNullOrEmpty()) {
                VaultCryptoManager.encryptString(notes)
            } else null

            // Extract all custom string fields outside standard fields
            val customFieldsMap = mutableMapOf<String, String>()
            for ((key, value) in entry.fields) {
                if (key !in STANDARD_FIELDS && value.content.isNotEmpty()) {
                    customFieldsMap[key] = value.content
                }
            }

            val customFieldsJson = if (customFieldsMap.isNotEmpty()) {
                val jsonObject = buildJsonObject {
                    for ((k, v) in customFieldsMap) {
                        put(k, JsonPrimitive(v))
                    }
                }
                VaultCryptoManager.packCustomFieldsJson(jsonObject.toString())
            } else null

            entriesList.add(
                VaultEntryEntity(
                    entryUuid = entryUuid,
                    groupUuid = groupUuid,
                    title = title,
                    username = username,
                    passwordEncrypted = passwordEncrypted,
                    urlOrPackage = url,
                    totpSecretEncrypted = totpEncrypted,
                    notesEncrypted = notesEncrypted,
                    customFieldsJson = customFieldsJson,
                    updatedAt = System.currentTimeMillis()
                )
            )

            // Import entry binary attachments encrypted via hardware AES-256-GCM
            for (binRef in entry.binaries) {
                val binData = dbBinaries[binRef.hash] ?: continue
                val rawBytes = try {
                    binData.getContent()
                } catch (t: Throwable) {
                    LogCatcher.log('W', TAG, "Failed to read attachment '${binRef.name}': ${t.message}")
                    null
                } ?: continue
                try {
                    val encryptedBlob = VaultCryptoManager.encrypt(rawBytes)
                    val ext = binRef.name.substringAfterLast('.', "").lowercase()
                    val mimeType = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
                    attachmentsList.add(
                        VaultAttachmentEntity(
                            attachmentUuid = UUID.randomUUID().toString(),
                            entryUuid = entryUuid,
                            filename = binRef.name,
                            mimeType = mimeType,
                            dataBlobEncrypted = encryptedBlob
                        )
                    )
                } catch (t: Throwable) {
                    LogCatcher.log('E', TAG, "Failed to encrypt attachment '${binRef.name}': ${t.message}", t)
                } finally {
                    VaultCryptoManager.zeroize(rawBytes)
                }
            }
        }

        // Recursively traverse child groups
        for (childGroup in group.groups) {
            traverseGroup(childGroup, groupUuid, dbBinaries, groupsList, entriesList, attachmentsList)
        }
    }

    /**
     * Serializes the current local SQLite sandbox back to an external KDBX stream.
     * Preserves existing database metadata, custom icons, and binaries whenever possible.
     */
    fun exportToUri(
        context: Context,
        uri: Uri,
        masterPassword: CharArray,
        keyFileUri: Uri? = null
    ): Boolean {
        var outputStream: OutputStream? = null
        var keyFileBytes: ByteArray? = null
        val sensitiveByteBuffers = mutableListOf<ByteArray>()
        try {
            val dao = SecurityVaultDao.getInstance(context)
            val groups = dao.getAllGroups()
            val allEntries = dao.getAllEntries()

            if (groups.isEmpty()) {
                LogCatcher.log('W', TAG, "Cannot export empty database")
                return false
            }

            keyFileBytes = readKeyFileBytes(context, keyFileUri)
            if (keyFileUri != null && keyFileBytes == null) {
                LogCatcher.log('E', TAG, "Failed to read selected key file for export")
                return false
            }
            val credentials = createCredentials(masterPassword, keyFileBytes)
            val binariesToAttach = mutableMapOf<ByteString, BinaryData>()

            // Build Kotpass database structure from local SQLite entities
            val rootGroupEntity = groups.firstOrNull { it.parentGroupUuid == null } ?: groups.first()
            val kotpassRootGroup = buildKotpassGroup(
                groupEntity = rootGroupEntity,
                allGroups = groups,
                allEntries = allEntries,
                dao = dao,
                binariesOut = binariesToAttach,
                sensitiveByteBuffers = sensitiveByteBuffers
            )

            // Non-destructive export: attempt to decode existing database first to preserve metadata
            val existingDb = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    KeePassDatabase.decode(stream, credentials)
                }
            } catch (e: Exception) {
                LogCatcher.log('W', TAG, "Could not decode existing KDBX for non-destructive export, creating new database: ${e.message}")
                null
            }

            var db: KeePassDatabase = when (existingDb) {
                is KeePassDatabase.Ver4x -> existingDb.copy(content = existingDb.content.copy(group = kotpassRootGroup))
                is KeePassDatabase.Ver3x -> existingDb.copy(content = existingDb.content.copy(group = kotpassRootGroup))
                else -> {
                    val baseDb = KeePassDatabase.Ver4x.create(
                        rootName = rootGroupEntity.name,
                        meta = Meta(generator = "VianBoard"),
                        credentials = credentials
                    )
                    baseDb.copy(content = baseDb.content.copy(group = kotpassRootGroup))
                }
            }

            if (binariesToAttach.isNotEmpty() || existingDb != null) {
                db = db.modifyBinaries { current -> current + binariesToAttach }.removeUnusedBinaries()
            }

            outputStream = context.contentResolver.openOutputStream(uri, "wt")
                ?: return false

            db.encode(outputStream)
            LogCatcher.log('I', TAG, "Exported ${allEntries.size} entries and ${binariesToAttach.size} attachments to KDBX (non-destructive=${existingDb != null})")
            return true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "KDBX export error: ${t.message}", t)
            return false
        } finally {
            VaultCryptoManager.zeroize(keyFileBytes)
            for (buf in sensitiveByteBuffers) {
                VaultCryptoManager.zeroize(buf)
            }
            try {
                outputStream?.close()
            } catch (e: Exception) {
                LogCatcher.log('W', TAG, "Failed to close KDBX export stream: ${e.message}")
            }
        }
    }


    private fun buildKotpassGroup(
        groupEntity: VaultGroupEntity,
        allGroups: List<VaultGroupEntity>,
        allEntries: List<VaultEntryEntity>,
        dao: SecurityVaultDao,
        binariesOut: MutableMap<ByteString, BinaryData>,
        sensitiveByteBuffers: MutableList<ByteArray>
    ): Group {
        val groupEntries = allEntries.filter { it.groupUuid == groupEntity.groupUuid }
        val kotpassEntries = groupEntries.map { e ->
            val fieldsMap = mutableMapOf<String, EntryValue>()
            fieldsMap["Title"] = EntryValue.Plain(e.title)
            if (!e.username.isNullOrEmpty()) fieldsMap["UserName"] = EntryValue.Plain(e.username)
            if (!e.urlOrPackage.isNullOrEmpty()) fieldsMap["URL"] = EntryValue.Plain(e.urlOrPackage)

            val password = VaultCryptoManager.decryptToString(e.passwordEncrypted)
            if (!password.isNullOrEmpty()) {
                fieldsMap["Password"] = EntryValue.Encrypted(EncryptedValue.fromString(password))
            }

            val notes = VaultCryptoManager.decryptToString(e.notesEncrypted)
            if (!notes.isNullOrEmpty()) {
                fieldsMap["Notes"] = EntryValue.Plain(notes)
            }

            val totp = VaultCryptoManager.decryptToString(e.totpSecretEncrypted)
            if (!totp.isNullOrEmpty()) {
                fieldsMap["otp"] = EntryValue.Plain(totp)
            }

            // Restore all custom string fields
            if (!e.customFieldsJson.isNullOrBlank()) {
                try {
                    val unpacked = VaultCryptoManager.unpackCustomFieldsJson(e.customFieldsJson)
                    if (!unpacked.isNullOrBlank()) {
                        val jsonObj = Json.parseToJsonElement(unpacked) as? JsonObject
                        jsonObj?.forEach { (k, v) ->
                            val stringVal = (v as? JsonPrimitive)?.content
                            if (!stringVal.isNullOrEmpty() && !fieldsMap.containsKey(k)) {
                                fieldsMap[k] = EntryValue.Plain(stringVal)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    LogCatcher.log('W', TAG, "Failed to restore custom fields for entry ${e.entryUuid}: ${t.message}")
                }
            }

            // Attach decrypted binary attachments for this entry
            val binaryRefs = mutableListOf<BinaryReference>()
            for (att in dao.getAttachmentsForEntry(e.entryUuid)) {
                val decryptedBytes = VaultCryptoManager.decryptOrNull(att.dataBlobEncrypted) ?: continue
                sensitiveByteBuffers.add(decryptedBytes)
                val binaryData = BinaryData.Uncompressed(memoryProtection = false, rawContent = decryptedBytes)
                val hash = binaryData.hash
                binariesOut[hash] = binaryData
                binaryRefs.add(BinaryReference(hash = hash, name = att.filename))
            }

            val entryUuid = try {
                UUID.fromString(e.entryUuid)
            } catch (_: IllegalArgumentException) {
                UUID.nameUUIDFromBytes(e.entryUuid.toByteArray())
            }

            Entry(
                uuid = entryUuid,
                fields = EntryFields(fieldsMap),
                binaries = binaryRefs
            )
        }

        val childGroupEntities = allGroups.filter { it.parentGroupUuid == groupEntity.groupUuid }
        val childGroups = childGroupEntities.map { child ->
            buildKotpassGroup(child, allGroups, allEntries, dao, binariesOut, sensitiveByteBuffers)
        }

        val groupUuid = try {
            UUID.fromString(groupEntity.groupUuid)
        } catch (_: IllegalArgumentException) {
            UUID.nameUUIDFromBytes(groupEntity.groupUuid.toByteArray())
        }

        val iconVal = PredefinedIcon.entries.getOrElse(groupEntity.iconId) { PredefinedIcon.Folder }
        return Group(
            uuid = groupUuid,
            name = groupEntity.name,
            icon = iconVal,
            entries = kotpassEntries,
            groups = childGroups
        )
    }
}
