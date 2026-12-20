// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.vault.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import androidx.core.database.sqlite.transaction
import helium314.keyboard.latin.utils.LogCatcher
import java.io.File
import java.util.UUID

/**
 * Thread-safe Data Access Object for the Security Vault sandbox database.
 * Provides optimized, indexed queries for in-keyboard auto-matching,
 * folder tree rendering, and full CRUD operations in Settings.
 */
sealed class VaultReadResult<out T> {
    data class Success<T>(val value: T) : VaultReadResult<T>()
    data class Failure(val cause: Throwable) : VaultReadResult<Nothing>()
}

class SecurityVaultDao private constructor(
    private val context: Context,
    private val dbHelper: SecurityVaultDatabase
) {


    interface Listener {
        fun onSecurityVaultDataChanged()
    }

    private val listeners = mutableListOf<Listener>()

    fun addListener(listener: Listener) = synchronized(listeners) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) = synchronized(listeners) {
        listeners.remove(listener)
    }

    private fun notifyDataChanged() {
        val copy = synchronized(listeners) { listeners.toList() }
        for (l in copy) {
            try {
                l.onSecurityVaultDataChanged()
            } catch (t: Throwable) {
                LogCatcher.log('E', TAG, "Vault listener callback failed")
            }
        }
    }

    // --- Groups (Folders) CRUD ---

    fun insertOrUpdateGroup(group: VaultGroupEntity): Boolean = synchronized(this) {
        try {
            val cv = ContentValues().apply {
                put(SecurityVaultDatabase.COLUMN_GROUP_UUID, group.groupUuid)
                put(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID, group.parentGroupUuid)
                put(SecurityVaultDatabase.COLUMN_GROUP_NAME, group.name)
                put(SecurityVaultDatabase.COLUMN_GROUP_ICON_ID, group.iconId)
            }
            var success = false
            dbHelper.writableDatabase.transaction {
                // UPDATE first to avoid SQLite CONFLICT_REPLACE delete+insert triggering ON DELETE CASCADE on vault_entries.
                val updatedRows = update(
                    SecurityVaultDatabase.TABLE_GROUPS,
                    cv,
                    "${SecurityVaultDatabase.COLUMN_GROUP_UUID} = ?",
                    arrayOf(group.groupUuid)
                )
                success = if (updatedRows > 0) {
                    true
                } else {
                    if (insert(SecurityVaultDatabase.TABLE_GROUPS, null, cv) == -1L) {
                        throw IllegalStateException("Vault group replacement insert failed")
                    } != -1L
                }
            }
            if (success) notifyDataChanged()
            return success
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group write failed")
            return false
        }
    }

    fun ensureRootGroup(defaultName: String = DEFAULT_ROOT_NAME): VaultGroupEntity = synchronized(this) {
        val existingGroups = getAllGroups()
        if (existingGroups.isNotEmpty()) {
            existingGroups.firstOrNull { it.parentGroupUuid == null }?.let { return it }
            // Heal orphan hierarchy by attaching dangling groups under a single canonical root.
            val groupIds = existingGroups.mapTo(HashSet()) { it.groupUuid }
            val healedRoot = VaultGroupEntity(
                groupUuid = UUID.randomUUID().toString(),
                parentGroupUuid = null,
                name = defaultName,
                iconId = 0
            )
            dbHelper.writableDatabase.transaction {
                val rootCv = ContentValues().apply {
                    put(SecurityVaultDatabase.COLUMN_GROUP_UUID, healedRoot.groupUuid)
                    putNull(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID)
                    put(SecurityVaultDatabase.COLUMN_GROUP_NAME, healedRoot.name)
                    put(SecurityVaultDatabase.COLUMN_GROUP_ICON_ID, healedRoot.iconId)
                }
                insert(SecurityVaultDatabase.TABLE_GROUPS, null, rootCv)
                for (group in existingGroups) {
                    if (group.parentGroupUuid !in groupIds) {
                        val parentCv = ContentValues().apply {
                            put(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID, healedRoot.groupUuid)
                        }
                        update(
                            SecurityVaultDatabase.TABLE_GROUPS,
                            parentCv,
                            "${SecurityVaultDatabase.COLUMN_GROUP_UUID} = ?",
                            arrayOf(group.groupUuid)
                        )
                    }
                }
            }
            notifyDataChanged()
            return healedRoot
        }

        val root = VaultGroupEntity(
            groupUuid = UUID.randomUUID().toString(),
            parentGroupUuid = null,
            name = defaultName,
            iconId = 0
        )
        insertOrUpdateGroup(root)
        return root
    }

    fun createFolder(name: String, parentGroupUuid: String?): VaultGroupEntity? = synchronized(this) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return null
        val resolvedParentUuid = if (!parentGroupUuid.isNullOrBlank() && getGroup(parentGroupUuid) != null) {
            parentGroupUuid
        } else {
            ensureRootGroup().groupUuid
        }
        val folder = VaultGroupEntity(
            groupUuid = UUID.randomUUID().toString(),
            parentGroupUuid = resolvedParentUuid,
            name = trimmedName,
            iconId = 0
        )
        return if (insertOrUpdateGroup(folder)) folder else null
    }

    fun renameGroup(groupUuid: String, newName: String): Boolean = synchronized(this) {
        val trimmedName = newName.trim()
        if (trimmedName.isEmpty()) return false
        try {
            val cv = ContentValues().apply {
                put(SecurityVaultDatabase.COLUMN_GROUP_NAME, trimmedName)
            }
            val rows = dbHelper.writableDatabase.update(
                SecurityVaultDatabase.TABLE_GROUPS,
                cv,
                "${SecurityVaultDatabase.COLUMN_GROUP_UUID} = ?",
                arrayOf(groupUuid)
            )
            val success = rows > 0
            if (success) notifyDataChanged()
            return success
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group rename failed")
            return false
        }
    }

    fun getDescendantGroupUuids(
        rootGroupUuids: Set<String>,
        allGroups: List<VaultGroupEntity> = getAllGroups()
    ): Set<String> {
        if (rootGroupUuids.isEmpty()) return emptySet()
        val childrenByParent = allGroups.groupBy { it.parentGroupUuid }
        val descendants = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        rootGroupUuids.forEach { queue.addLast(it) }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (child in childrenByParent[current].orEmpty()) {
                if (child.groupUuid !in rootGroupUuids && descendants.add(child.groupUuid)) {
                    queue.addLast(child.groupUuid)
                }
            }
        }
        return descendants
    }

    fun moveItems(
        entryUuids: Set<String>,
        groupUuids: Set<String>,
        targetGroupUuid: String
    ): Boolean = synchronized(this) {
        if (entryUuids.isEmpty() && groupUuids.isEmpty()) return false
        try {
            if (getGroup(targetGroupUuid) == null) {
                LogCatcher.log('W', TAG, "moveItems aborted: target group missing")
                return false
            }
            val allGroups = getAllGroups()
            val groupMap = allGroups.associateBy { it.groupUuid }
            // Never allow moving a canonical root group inside another folder.
            if (groupUuids.any { groupMap[it]?.parentGroupUuid == null }) {
                LogCatcher.log('W', TAG, "moveItems aborted: cannot move root group")
                return false
            }
            val descendants = getDescendantGroupUuids(groupUuids, allGroups)
            if (targetGroupUuid in groupUuids || targetGroupUuid in descendants) {
                LogCatcher.log('W', TAG, "moveItems aborted: cyclic folder move rejected")
                return false
            }

            val now = System.currentTimeMillis()
            var movedCount = 0
            dbHelper.writableDatabase.transaction {
                for (groupUuid in groupUuids) {
                    val cv = ContentValues().apply {
                        put(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID, targetGroupUuid)
                    }
                    movedCount += update(
                        SecurityVaultDatabase.TABLE_GROUPS,
                        cv,
                        "${SecurityVaultDatabase.COLUMN_GROUP_UUID} = ?",
                        arrayOf(groupUuid)
                    )
                }
                for (entryUuid in entryUuids) {
                    val cv = ContentValues().apply {
                        put(SecurityVaultDatabase.COLUMN_ENTRY_GROUP_UUID, targetGroupUuid)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_UPDATED_AT, now)
                    }
                    movedCount += update(
                        SecurityVaultDatabase.TABLE_ENTRIES,
                        cv,
                        "${SecurityVaultDatabase.COLUMN_ENTRY_UUID} = ?",
                        arrayOf(entryUuid)
                    )
                }
            }
            val success = movedCount > 0
            if (success) notifyDataChanged()
            return success
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault move operation failed")
            return false
        }
    }

    fun deleteItems(
        entryUuids: Set<String>,
        groupUuids: Set<String>
    ): Boolean = synchronized(this) {
        if (entryUuids.isEmpty() && groupUuids.isEmpty()) return false
        try {
            val allGroups = getAllGroups()
            val groupMap = allGroups.associateBy { it.groupUuid }
            val nonRootGroupUuids = groupUuids.filterTo(LinkedHashSet()) { uuid ->
                val g = groupMap[uuid]
                g != null && g.parentGroupUuid != null
            }
            return deleteGroupsAndEntriesInternal(nonRootGroupUuids, entryUuids, allGroups)
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault delete operation failed")
            return false
        }
    }

    fun deleteGroup(groupUuid: String): Boolean = synchronized(this) {
        try {
            val allGroups = getAllGroups()
            if (allGroups.none { it.groupUuid == groupUuid }) return false
            return deleteGroupsAndEntriesInternal(setOf(groupUuid), emptySet(), allGroups)
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group delete failed")
            return false
        }
    }

    private fun deleteGroupsAndEntriesInternal(
        rootGroupsToDelete: Set<String>,
        directEntriesToDelete: Set<String>,
        allGroups: List<VaultGroupEntity>
    ): Boolean {
        val groupsToDelete = LinkedHashSet<String>(rootGroupsToDelete).apply {
            addAll(getDescendantGroupUuids(rootGroupsToDelete, allGroups))
        }
        val entriesToDelete = LinkedHashSet<String>(directEntriesToDelete)
        if (groupsToDelete.isNotEmpty()) {
            val allEntries = getAllEntries()
            for (entry in allEntries) {
                if (entry.groupUuid in groupsToDelete) {
                    entriesToDelete.add(entry.entryUuid)
                }
            }
        }
        if (groupsToDelete.isEmpty() && entriesToDelete.isEmpty()) return false

        val attachmentUuidsToDelete = collectAttachmentUuidsForEntries(entriesToDelete)
        var deletedRows = 0
        dbHelper.writableDatabase.transaction {
            for (chunk in entriesToDelete.chunked(400)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = chunk.toTypedArray()
                delete(
                    SecurityVaultDatabase.TABLE_ATTACHMENTS,
                    "${SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID} IN ($placeholders)",
                    args
                )
                deletedRows += delete(
                    SecurityVaultDatabase.TABLE_ENTRIES,
                    "${SecurityVaultDatabase.COLUMN_ENTRY_UUID} IN ($placeholders)",
                    args
                )
            }
            for (chunk in groupsToDelete.chunked(400)) {
                val placeholders = chunk.joinToString(",") { "?" }
                deletedRows += delete(
                    SecurityVaultDatabase.TABLE_GROUPS,
                    "${SecurityVaultDatabase.COLUMN_GROUP_UUID} IN ($placeholders)",
                    chunk.toTypedArray()
                )
            }
            execSQL(
                "DELETE FROM ${SecurityVaultDatabase.TABLE_BOOKMARKS} " +
                    "WHERE ${SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID} NOT IN " +
                    "(SELECT ${SecurityVaultDatabase.COLUMN_ENTRY_UUID} FROM ${SecurityVaultDatabase.TABLE_ENTRIES})"
            )
        }
        deleteAttachmentFiles(attachmentUuidsToDelete)
        val success = deletedRows > 0
        if (success) notifyDataChanged()
        return success
    }

    private fun collectAttachmentUuidsForEntries(entryUuids: Set<String>): List<String> {
        if (entryUuids.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        for (chunk in entryUuids.chunked(400)) {
            val placeholders = chunk.joinToString(",") { "?" }
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ATTACHMENTS,
                arrayOf(SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID),
                "${SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID} IN ($placeholders)",
                chunk.toTypedArray(),
                null,
                null,
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(cursor.getString(0))
                }
            }
        }
        return result
    }

    private fun deleteAttachmentFiles(attachmentUuids: List<String>) {
        if (attachmentUuids.isEmpty()) return
        val dir = getAttachmentsDir()
        for (attUuid in attachmentUuids) {
            try {
                val file = File(dir, "$attUuid.bin")
                if (file.exists()) file.delete()
            } catch (e: Exception) {
                LogCatcher.log('W', TAG, "Vault attachment cleanup failed")
            }
        }
    }

    fun getGroup(groupUuid: String): VaultGroupEntity? = synchronized(this) {
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_GROUPS,
                null,
                "${SecurityVaultDatabase.COLUMN_GROUP_UUID} = ?",
                arrayOf(groupUuid),
                null,
                null,
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return parseGroup(cursor)
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group lookup failed")
        }
        return null
    }

    fun getAllGroups(): List<VaultGroupEntity> = synchronized(this) {
        when (val result = getAllGroupsResult()) {
            is VaultReadResult.Success -> result.value
            is VaultReadResult.Failure ->
                throw IllegalStateException("Unable to read Security Vault groups", result.cause)
        }
    }

    fun getAllGroupsResult(): VaultReadResult<List<VaultGroupEntity>> = synchronized(this) {
        if (dbHelper.isRecoveryRequired()) {
            return VaultReadResult.Failure(IllegalStateException("Previously initialized Security Vault database is missing"))
        }
        try {
            val result = mutableListOf<VaultGroupEntity>()
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_GROUPS, null, null, null, null, null,
                "${SecurityVaultDatabase.COLUMN_GROUP_NAME} ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) result.add(parseGroup(cursor))
            }
            VaultReadResult.Success(result)
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group read failed")
            VaultReadResult.Failure(t)
        }
    }

    fun isRecoveryRequired(): Boolean = dbHelper.isRecoveryRequired()

    fun getChildGroups(parentGroupUuid: String?): List<VaultGroupEntity> = synchronized(this) {
        val result = mutableListOf<VaultGroupEntity>()
        try {
            val selection = if (parentGroupUuid == null) {
                "${SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID} IS NULL"
            } else {
                "${SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID} = ?"
            }
            val selectionArgs = if (parentGroupUuid == null) null else arrayOf(parentGroupUuid)

            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_GROUPS,
                null,
                selection,
                selectionArgs,
                null,
                null,
                "${SecurityVaultDatabase.COLUMN_GROUP_NAME} ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(parseGroup(cursor))
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault child-group read failed")
        }
        return result
    }

    fun getGroupCount(): Int = getGroupCountOrThrow()

    /** Strict variant for destructive-operation guards; read failures must never look like zero. */
    fun getGroupCountOrThrow(): Int = synchronized(this) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_GROUPS}",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw IllegalStateException("Vault group count unavailable")
            cursor.getInt(0)
        }
    }

    // --- Entries CRUD ---

    fun insertOrUpdateEntry(entry: VaultEntryEntity): Boolean = synchronized(this) {
        try {
            val cv = ContentValues().apply {
                put(SecurityVaultDatabase.COLUMN_ENTRY_UUID, entry.entryUuid)
                put(SecurityVaultDatabase.COLUMN_ENTRY_GROUP_UUID, entry.groupUuid)
                put(SecurityVaultDatabase.COLUMN_ENTRY_TITLE, entry.title)
                put(SecurityVaultDatabase.COLUMN_ENTRY_USERNAME, entry.username)
                put(SecurityVaultDatabase.COLUMN_ENTRY_PASSWORD, entry.passwordEncrypted)
                put(SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG, entry.urlOrPackage)
                put(SecurityVaultDatabase.COLUMN_ENTRY_TOTP, entry.totpSecretEncrypted)
                put(SecurityVaultDatabase.COLUMN_ENTRY_NOTES, entry.notesEncrypted)
                put(SecurityVaultDatabase.COLUMN_ENTRY_CUSTOM_FIELDS, entry.customFieldsJson)
                put(SecurityVaultDatabase.COLUMN_ENTRY_UPDATED_AT, entry.updatedAt)
            }
            var success = false
            dbHelper.writableDatabase.transaction {
                // UPDATE first to avoid SQLite CONFLICT_REPLACE delete+insert triggering ON DELETE CASCADE on vault_attachments.
                val updatedRows = update(
                    SecurityVaultDatabase.TABLE_ENTRIES,
                    cv,
                    "${SecurityVaultDatabase.COLUMN_ENTRY_UUID} = ?",
                    arrayOf(entry.entryUuid)
                )
                success = if (updatedRows > 0) {
                    true
                } else {
                    if (insert(SecurityVaultDatabase.TABLE_ENTRIES, null, cv) == -1L) {
                        throw IllegalStateException("Vault entry replacement insert failed")
                    } != -1L
                }
            }
            if (success) notifyDataChanged()
            return success
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault entry write failed")
            return false
        }
    }

    fun deleteEntry(entryUuid: String): Boolean = synchronized(this) {
        try {
            val attachmentUuids = collectAttachmentUuidsForEntries(setOf(entryUuid))
            var rows = 0
            dbHelper.writableDatabase.transaction {
                delete(
                    SecurityVaultDatabase.TABLE_ATTACHMENTS,
                    "${SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID} = ?",
                    arrayOf(entryUuid)
                )
                rows = delete(
                    SecurityVaultDatabase.TABLE_ENTRIES,
                    "${SecurityVaultDatabase.COLUMN_ENTRY_UUID} = ?",
                    arrayOf(entryUuid)
                )
                delete(
                    SecurityVaultDatabase.TABLE_BOOKMARKS,
                    "${SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID} = ?",
                    arrayOf(entryUuid)
                )
            }
            deleteAttachmentFiles(attachmentUuids)
            val success = rows > 0
            if (success) notifyDataChanged()
            return success
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault entry delete failed")
            return false
        }
    }

    fun getEntry(entryUuid: String): VaultEntryEntity? = synchronized(this) {
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ENTRIES,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_UUID} = ?",
                arrayOf(entryUuid),
                null,
                null,
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return parseEntry(cursor)
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault entry lookup failed")
        }
        return null
    }

    fun getAllEntries(): List<VaultEntryEntity> = synchronized(this) {
        when (val result = getAllEntriesResult()) {
            is VaultReadResult.Success -> result.value
            is VaultReadResult.Failure ->
                throw IllegalStateException("Unable to read Security Vault entries", result.cause)
        }
    }

    fun getAllEntriesResult(): VaultReadResult<List<VaultEntryEntity>> = synchronized(this) {
        if (dbHelper.isRecoveryRequired()) {
            return VaultReadResult.Failure(IllegalStateException("Previously initialized Security Vault database is missing"))
        }
        try {
            val result = mutableListOf<VaultEntryEntity>()
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ENTRIES, null, null, null, null, null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_TITLE} COLLATE NOCASE ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) result.add(parseEntry(cursor))
            }
            VaultReadResult.Success(result)
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault entry read failed")
            VaultReadResult.Failure(t)
        }
    }

    fun getEntriesByGroup(groupUuid: String): List<VaultEntryEntity> = synchronized(this) {
        val result = mutableListOf<VaultEntryEntity>()
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ENTRIES,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_GROUP_UUID} = ?",
                arrayOf(groupUuid),
                null,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_TITLE} COLLATE NOCASE ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(parseEntry(cursor))
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault group-entry read failed")
        }
        return result
    }

    fun getRecentEntries(limit: Int = 15): List<VaultEntryEntity> = synchronized(this) {
        val result = mutableListOf<VaultEntryEntity>()
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ENTRIES,
                null,
                null,
                null,
                null,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_UPDATED_AT} DESC",
                limit.toString()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(parseEntry(cursor))
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault recent-entry read failed")
        }
        return result
    }

    /**
     * Fast indexed search matching active package name or web domain hint.
     * Used by SuggestionStripView to render instant credential pills.
     */
    fun findByPackageOrUrl(query: String): List<VaultEntryEntity> = synchronized(this) {
        if (query.isBlank()) return emptyList()
        val trimmed = query.trim()
        val result = mutableListOf<VaultEntryEntity>()
        try {
            val wildQuery = "%$trimmed%"
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ENTRIES,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG} LIKE ? OR ${SecurityVaultDatabase.COLUMN_ENTRY_TITLE} LIKE ?",
                arrayOf(wildQuery, wildQuery),
                null,
                null,
                "${SecurityVaultDatabase.COLUMN_ENTRY_TITLE} COLLATE NOCASE ASC",
                "10"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(parseEntry(cursor))
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault credential lookup failed")
        }
        return result
    }

    fun getEntryCount(): Int = getEntryCountOrThrow()

    /** Returns app-only bookmarks keyed by the stable KDBX entry UUID. */
    /** Strict count used before import; never treat a query failure as an empty vault. */
    fun getEntryCountOrThrow(): Int = synchronized(this) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ENTRIES}",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw IllegalStateException("Vault entry count unavailable")
            cursor.getInt(0)
        }
    }

    fun getAttachmentCountOrThrow(): Int = synchronized(this) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ATTACHMENTS}",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw IllegalStateException("Vault attachment count unavailable")
            cursor.getInt(0)
        }
    }

    fun getBookmarkedEntryUuids(): Set<String> = synchronized(this) {
        when (val result = getBookmarkedEntryUuidsResult()) {
            is VaultReadResult.Success -> result.value
            is VaultReadResult.Failure ->
                throw IllegalStateException("Unable to read Security Vault favorites", result.cause)
        }
    }

    fun getBookmarkedEntryUuidsResult(): VaultReadResult<Set<String>> = synchronized(this) {
        if (dbHelper.isRecoveryRequired()) {
            return VaultReadResult.Failure(IllegalStateException("Previously initialized Security Vault database is missing"))
        }
        try {
            val result = LinkedHashSet<String>()
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_BOOKMARKS,
                arrayOf(SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID),
                null, null, null, null, null
            ).use { cursor ->
                while (cursor.moveToNext()) result.add(cursor.getString(0))
            }
            VaultReadResult.Success(result)
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault favorites read failed")
            VaultReadResult.Failure(t)
        }
    }

    fun setEntryBookmarked(entryUuid: String, bookmarked: Boolean): Boolean = synchronized(this) {
        try {
            val db = dbHelper.writableDatabase
            val changed = if (bookmarked) {
                val values = ContentValues().apply {
                    put(SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID, entryUuid)
                    put(SecurityVaultDatabase.COLUMN_BOOKMARK_CREATED_AT, System.currentTimeMillis())
                }
                db.insertWithOnConflict(
                    SecurityVaultDatabase.TABLE_BOOKMARKS,
                    null,
                    values,
                    android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
                ) != -1L
            } else {
                db.delete(
                    SecurityVaultDatabase.TABLE_BOOKMARKS,
                    SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID + " = ?",
                    arrayOf(entryUuid)
                ) > 0
            }
            if (changed) notifyDataChanged()
            changed
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault favorite update failed")
            false
        }
    }

    // --- Attachments CRUD ---

    private fun getAttachmentsDir(): File {
        val dir = File(context.noBackupFilesDir, "vault_attachments")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun prepareAttachmentBlob(attachmentUuid: String, blob: ByteArray?): ByteArray? {
        if (blob == null) return null
        return if (blob.size > 128 * 1024) {
            try {
                val file = File(getAttachmentsDir(), "$attachmentUuid.bin")
                file.writeBytes(blob)
                "FILE:$attachmentUuid".toByteArray(Charsets.UTF_8)
            } catch (t: Throwable) {
                LogCatcher.log('E', TAG, "Vault attachment offload failed")
                blob
            }
        } else {
            blob
        }
    }

    fun insertOrUpdateAttachment(attachment: VaultAttachmentEntity): Boolean = synchronized(this) {
        try {
            val storedBlob = prepareAttachmentBlob(attachment.attachmentUuid, attachment.dataBlobEncrypted)
            val cv = ContentValues().apply {
                put(SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID, attachment.attachmentUuid)
                put(SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID, attachment.entryUuid)
                put(SecurityVaultDatabase.COLUMN_ATTACHMENT_FILENAME, attachment.filename)
                put(SecurityVaultDatabase.COLUMN_ATTACHMENT_MIME_TYPE, attachment.mimeType)
                put(SecurityVaultDatabase.COLUMN_ATTACHMENT_DATA_BLOB, storedBlob)
            }
            val rowId = dbHelper.writableDatabase.insertWithOnConflict(
                SecurityVaultDatabase.TABLE_ATTACHMENTS,
                null,
                cv,
                android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
            )
            return rowId != -1L
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault attachment write failed")
            return false
        }
    }

    fun deleteAttachment(attachmentUuid: String): Boolean = synchronized(this) {
        try {
            try {
                val file = File(getAttachmentsDir(), "$attachmentUuid.bin")
                if (file.exists()) file.delete()
            } catch (e: Exception) {
                LogCatcher.log('W', TAG, "Vault attachment cleanup failed")
            }

            val rows = dbHelper.writableDatabase.delete(
                SecurityVaultDatabase.TABLE_ATTACHMENTS,
                "${SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID} = ?",
                arrayOf(attachmentUuid)
            )
            return rows > 0
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault attachment delete failed")
            return false
        }
    }


    fun getAttachmentsForEntry(entryUuid: String): List<VaultAttachmentEntity> = synchronized(this) {
        val result = mutableListOf<VaultAttachmentEntity>()
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ATTACHMENTS,
                null,
                "${SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID} = ?",
                arrayOf(entryUuid),
                null,
                null,
                "${SecurityVaultDatabase.COLUMN_ATTACHMENT_FILENAME} ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(parseAttachment(cursor))
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault attachment list read failed")
        }
        return result
    }

    fun getAttachment(attachmentUuid: String): VaultAttachmentEntity? = synchronized(this) {
        try {
            dbHelper.readableDatabase.query(
                SecurityVaultDatabase.TABLE_ATTACHMENTS,
                null,
                "${SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID} = ?",
                arrayOf(attachmentUuid),
                null,
                null,
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return parseAttachment(cursor)
                }
            }
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Vault attachment read failed")
        }
        return null
    }

    // --- Bulk Operations (Used by KDBX Import & Sync Engine) ---

    fun replaceAllWith(
        groups: List<VaultGroupEntity>,
        entries: List<VaultEntryEntity>,
        attachments: List<VaultAttachmentEntity>,
        allowReplaceExisting: Boolean = false
    ): Boolean = synchronized(this) {
        var snapshotCreatedForThisImport = false
        var replacementTransactionStarted = false
        var replacementTransactionCommitted = false
        try {
            val preflightDb = dbHelper.writableDatabase
            val existingEntries = preflightDb.rawQuery(
                "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ENTRIES}", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            val existingGroups = preflightDb.rawQuery(
                "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_GROUPS}", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            val existingAttachments = preflightDb.rawQuery(
                "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ATTACHMENTS}", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            val hasExistingContent = existingEntries > 0 || existingGroups > 0 || existingAttachments > 0
            if (!allowReplaceExisting && hasExistingContent) {
                throw IllegalStateException("Replacing a populated Security Vault requires explicit confirmation")
            }
            if (allowReplaceExisting && hasExistingContent) {
                if (!createPreImportSnapshot()) {
                    throw IllegalStateException("Could not preserve a local recovery snapshot; import was stopped")
                }
                snapshotCreatedForThisImport = true
            }

            replacementTransactionStarted = true
            dbHelper.writableDatabase.transaction {
                // Repeat the destructive-operation guard inside the transaction in case the
                // local database changed between preflight and transaction start.
                val transactionEntries = rawQuery(
                    "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ENTRIES}", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
                val transactionGroups = rawQuery(
                    "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_GROUPS}", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
                val transactionAttachments = rawQuery(
                    "SELECT COUNT(*) FROM ${SecurityVaultDatabase.TABLE_ATTACHMENTS}", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
                if (!allowReplaceExisting && (transactionEntries > 0 || transactionGroups > 0 || transactionAttachments > 0)) {
                    throw IllegalStateException("Replacing a populated Security Vault requires explicit confirmation")
                }

                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_ATTACHMENTS}")
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_ENTRIES}")
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_GROUPS}")

                for (g in groups) {
                    val cv = ContentValues().apply {
                        put(SecurityVaultDatabase.COLUMN_GROUP_UUID, g.groupUuid)
                        put(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID, g.parentGroupUuid)
                        put(SecurityVaultDatabase.COLUMN_GROUP_NAME, g.name)
                        put(SecurityVaultDatabase.COLUMN_GROUP_ICON_ID, g.iconId)
                    }
                    insert(SecurityVaultDatabase.TABLE_GROUPS, null, cv)
                }

                for (e in entries) {
                    val cv = ContentValues().apply {
                        put(SecurityVaultDatabase.COLUMN_ENTRY_UUID, e.entryUuid)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_GROUP_UUID, e.groupUuid)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_TITLE, e.title)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_USERNAME, e.username)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_PASSWORD, e.passwordEncrypted)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG, e.urlOrPackage)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_TOTP, e.totpSecretEncrypted)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_NOTES, e.notesEncrypted)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_CUSTOM_FIELDS, e.customFieldsJson)
                        put(SecurityVaultDatabase.COLUMN_ENTRY_UPDATED_AT, e.updatedAt)
                    }
                    insert(SecurityVaultDatabase.TABLE_ENTRIES, null, cv)
                }

                for (a in attachments) {
                    val storedBlob = prepareAttachmentBlob(a.attachmentUuid, a.dataBlobEncrypted)
                    val cv = ContentValues().apply {
                        put(SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID, a.attachmentUuid)
                        put(SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID, a.entryUuid)
                        put(SecurityVaultDatabase.COLUMN_ATTACHMENT_FILENAME, a.filename)
                        put(SecurityVaultDatabase.COLUMN_ATTACHMENT_MIME_TYPE, a.mimeType)
                        put(SecurityVaultDatabase.COLUMN_ATTACHMENT_DATA_BLOB, storedBlob)
                    }
                    if (insert(SecurityVaultDatabase.TABLE_ATTACHMENTS, null, cv) == -1L) {
                        throw IllegalStateException("Vault attachment replacement insert failed")
                    }
                }

                // Keep bookmarks for UUIDs still present in the imported KDBX; prune orphaned ones.
                execSQL(
                    "DELETE FROM ${SecurityVaultDatabase.TABLE_BOOKMARKS} " +
                        "WHERE ${SecurityVaultDatabase.COLUMN_BOOKMARK_ENTRY_UUID} NOT IN " +
                        "(SELECT ${SecurityVaultDatabase.COLUMN_ENTRY_UUID} FROM ${SecurityVaultDatabase.TABLE_ENTRIES})"
                )
            }
            replacementTransactionCommitted = true
            dbHelper.markRecovered()
            LogCatcher.log('I', TAG, "Security Vault data replacement committed")
            notifyDataChanged()
            return true
        } catch (t: Throwable) {
            if (snapshotCreatedForThisImport) {
                val restored = runCatching { restorePreImportSnapshot() }.getOrDefault(false)
                if (!restored) {
                    LogCatcher.log('E', TAG, "Security Vault pre-import rollback restore failed")
                }
            } else if (replacementTransactionStarted && !replacementTransactionCommitted) {
                // No populated local vault existed to snapshot; remove any newly staged files.
                attachments.forEach { attachment ->
                    runCatching {
                        File(getAttachmentsDir(), "${attachment.attachmentUuid}.bin").delete()
                    }
                }
            }
            LogCatcher.log('E', TAG, "Security Vault data replacement failed")
            return false
        }
    }

    private fun recoverySnapshotDir(): File =
        File(context.noBackupFilesDir, "vault_import_recovery")

    private fun recoverySnapshotTempDir(): File =
        File(context.noBackupFilesDir, "vault_import_recovery_tmp")

    private fun recoverySnapshotPreviousDir(): File =
        File(context.noBackupFilesDir, "vault_import_recovery_previous")

    fun hasPreImportSnapshot(): Boolean {
        val dir = recoverySnapshotDir()
        return File(dir, SecurityVaultDatabase.DATABASE_NAME).isFile &&
            File(dir, "snapshot_timestamp.txt").isFile
    }

    /** Creates a single rolling app-private snapshot before a confirmed KDBX replacement. */
    private fun createPreImportSnapshot(): Boolean {
        return try {
            val database = dbHelper.writableDatabase
            database.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
                while (cursor.moveToNext()) { /* consume checkpoint result */ }
            }
            dbHelper.close()

            val sourceDb = File(context.noBackupFilesDir, SecurityVaultDatabase.DATABASE_NAME)
            if (!sourceDb.isFile) return false

            // Build and validate the new snapshot separately. The previous good snapshot is
            // retained until the new DB, WAL and attachment copy are complete.
            val tempDir = recoverySnapshotTempDir()
            if (tempDir.exists() && !tempDir.deleteRecursively()) return false
            if (!tempDir.mkdirs() && !tempDir.isDirectory) return false

            sourceDb.copyTo(File(tempDir, SecurityVaultDatabase.DATABASE_NAME), overwrite = true)
            val sourceWal = File(sourceDb.absolutePath + "-wal")
            if (sourceWal.isFile) {
                sourceWal.copyTo(
                    File(tempDir, SecurityVaultDatabase.DATABASE_NAME + "-wal"),
                    overwrite = true
                )
            }

            val sourceAttachments = getAttachmentsDir()
            if (sourceAttachments.exists() && !sourceAttachments.copyRecursively(
                    File(tempDir, "vault_attachments"),
                    overwrite = true
                )
            ) return false

            File(tempDir, "snapshot_timestamp.txt").writeText(System.currentTimeMillis().toString())

            val tempDb = File(tempDir, SecurityVaultDatabase.DATABASE_NAME)
            val validationDb = android.database.sqlite.SQLiteDatabase.openDatabase(
                tempDb.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
            )
            val isValid = try {
                validationDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == "ok"
                }
            } finally {
                validationDb.close()
            }
            if (!isValid) return false

            val finalDir = recoverySnapshotDir()
            val previousDir = recoverySnapshotPreviousDir()
            if (previousDir.exists() && !previousDir.deleteRecursively()) return false
            val hadPreviousSnapshot = finalDir.exists()
            if (hadPreviousSnapshot && !finalDir.renameTo(previousDir)) return false
            if (!tempDir.renameTo(finalDir)) {
                if (hadPreviousSnapshot) previousDir.renameTo(finalDir)
                return false
            }
            previousDir.deleteRecursively()
            true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Security Vault pre-import snapshot failed")
            false
        }
    }

    /** Restores the last pre-import local snapshot; the snapshot remains available until replaced. */
    fun restorePreImportSnapshot(): Boolean = synchronized(this) {
        try {
            val snapshotDir = recoverySnapshotDir()
            val snapshotDb = File(snapshotDir, SecurityVaultDatabase.DATABASE_NAME)
            if (!snapshotDb.isFile || !File(snapshotDir, "snapshot_timestamp.txt").isFile) return false

            // Validate the snapshot before touching the current database.
            val stagedAttachments = File(context.noBackupFilesDir, "vault_attachments_restore_tmp")
            if (stagedAttachments.exists() && !stagedAttachments.deleteRecursively()) return false
            val snapshotAttachments = File(snapshotDir, "vault_attachments")
            if (snapshotAttachments.exists() && !snapshotAttachments.copyRecursively(
                    stagedAttachments,
                    overwrite = true
                )
            ) return false

            val checkDb = android.database.sqlite.SQLiteDatabase.openDatabase(
                snapshotDb.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
            )
            val isValid = try {
                checkDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == "ok"
                }
            } finally {
                checkDb.close()
            }
            if (!isValid) return false

            dbHelper.close()
            val currentDb = File(context.noBackupFilesDir, SecurityVaultDatabase.DATABASE_NAME)
            File(currentDb.absolutePath + "-wal").delete()
            File(currentDb.absolutePath + "-shm").delete()
            snapshotDb.copyTo(currentDb, overwrite = true)
            val snapshotWal = File(snapshotDb.absolutePath + "-wal")
            if (snapshotWal.isFile) {
                snapshotWal.copyTo(
                    File(currentDb.absolutePath + "-wal"),
                    overwrite = true
                )
            }

            val currentAttachments = getAttachmentsDir()
            if (currentAttachments.exists() && !currentAttachments.deleteRecursively()) return false
            if (stagedAttachments.exists() && !stagedAttachments.renameTo(currentAttachments)) {
                if (!stagedAttachments.copyRecursively(currentAttachments, overwrite = true)) return false
            }
            dbHelper.markRecovered()
            notifyDataChanged()
            true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Security Vault pre-import restore failed")
            false
        }
    }

    fun clearAll(): Boolean = synchronized(this) {
        try {
            dbHelper.writableDatabase.transaction {
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_ATTACHMENTS}")
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_ENTRIES}")
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_GROUPS}")
                execSQL("DELETE FROM ${SecurityVaultDatabase.TABLE_BOOKMARKS}")
            }
            runCatching { getAttachmentsDir().deleteRecursively() }
                .onFailure { LogCatcher.log('W', TAG, "Security Vault attachment cleanup failed") }
            recoverySnapshotDir().deleteRecursively()
            recoverySnapshotTempDir().deleteRecursively()
            recoverySnapshotPreviousDir().deleteRecursively()
            File(context.noBackupFilesDir, "vault_attachments_restore_tmp").deleteRecursively()
            dbHelper.markRecovered()
            LogCatcher.log('I', TAG, "Security Vault database completely cleared")
            notifyDataChanged()
            return true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "Security Vault clear operation failed")
            return false
        }
    }

    // --- Cursor Parsers ---

    private fun parseGroup(cursor: Cursor): VaultGroupEntity {
        return VaultGroupEntity(
            groupUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_GROUP_UUID)),
            parentGroupUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_PARENT_GROUP_UUID)),
            name = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_GROUP_NAME)),
            iconId = cursor.getInt(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_GROUP_ICON_ID))
        )
    }

    private fun parseEntry(cursor: Cursor): VaultEntryEntity {
        val passCol = cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_PASSWORD)
        val totpCol = cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_TOTP)
        val notesCol = cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_NOTES)
        val customFieldsCol = cursor.getColumnIndex(SecurityVaultDatabase.COLUMN_ENTRY_CUSTOM_FIELDS)

        val customFields = if (customFieldsCol >= 0 && !cursor.isNull(customFieldsCol)) {
            cursor.getString(customFieldsCol)
        } else null

        return VaultEntryEntity(
            entryUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_UUID)),
            groupUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_GROUP_UUID)),
            title = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_TITLE)),
            username = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_USERNAME)),
            passwordEncrypted = if (cursor.isNull(passCol)) null else cursor.getBlob(passCol),
            urlOrPackage = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG)),
            totpSecretEncrypted = if (cursor.isNull(totpCol)) null else cursor.getBlob(totpCol),
            notesEncrypted = if (cursor.isNull(notesCol)) null else cursor.getBlob(notesCol),
            customFieldsJson = customFields,
            updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_UPDATED_AT))
        )
    }

    private fun parseAttachment(cursor: Cursor): VaultAttachmentEntity {
        val blobCol = cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ATTACHMENT_DATA_BLOB)
        val rawBlob = if (cursor.isNull(blobCol)) null else cursor.getBlob(blobCol)
        val resolvedBlob = if (rawBlob != null && rawBlob.size < 80 && String(rawBlob, Charsets.UTF_8).startsWith("FILE:")) {
            val fileUuid = String(rawBlob, Charsets.UTF_8).removePrefix("FILE:")
            val file = File(getAttachmentsDir(), "$fileUuid.bin")
            if (file.exists()) {
                try {
                    file.readBytes()
                } catch (t: Throwable) {
                    LogCatcher.log('E', TAG, "Security Vault attachment file read failed")
                    null
                }
            } else null
        } else {
            rawBlob
        }

        return VaultAttachmentEntity(
            attachmentUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ATTACHMENT_UUID)),
            entryUuid = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ATTACHMENT_ENTRY_UUID)),
            filename = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ATTACHMENT_FILENAME)),
            mimeType = cursor.getString(cursor.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ATTACHMENT_MIME_TYPE)),
            dataBlobEncrypted = resolvedBlob
        )
    }

    companion object {
        private const val TAG = "SecurityVaultDao"
        const val DEFAULT_ROOT_NAME = "Vault"

        @Volatile
        private var instance: SecurityVaultDao? = null

        fun getInstance(context: Context): SecurityVaultDao {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val db = SecurityVaultDatabase.getInstance(context)
                    SecurityVaultDao(context.applicationContext, db).also {
                        instance = it
                    }
                }
            }
        }


        fun resetInstance() {
            synchronized(this) {
                SecurityVaultDatabase.resetInstance()
                instance = null
            }
        }
    }
}
