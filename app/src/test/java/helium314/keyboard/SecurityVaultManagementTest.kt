// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.RotateDrawable
import android.graphics.drawable.VectorDrawable
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import helium314.keyboard.latin.R
import helium314.keyboard.security.vault.data.SecurityVaultDao
import helium314.keyboard.security.vault.data.SecurityVaultDatabase
import helium314.keyboard.security.vault.data.VaultReadResult
import helium314.keyboard.security.vault.data.VaultAttachmentEntity
import helium314.keyboard.security.vault.data.VaultEntryEntity
import helium314.keyboard.security.vault.data.VaultGroupEntity
import helium314.keyboard.security.vault.engine.KdbxRepository
import helium314.keyboard.settings.dialogs.buildVaultBreadcrumbPath
import helium314.keyboard.settings.dialogs.buildVaultFolderHierarchy
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityVaultManagementTest {
    private lateinit var context: Context
    private lateinit var dao: SecurityVaultDao

    @BeforeTest
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SecurityVaultDao.resetInstance()
        dao = SecurityVaultDao.getInstance(context)
        dao.clearAll()
    }

    @AfterTest
    fun tearDown() {
        dao.clearAll()
        SecurityVaultDao.resetInstance()
    }

    @Test
    fun ensureRootGroup_createsSingleCanonicalRoot_andCreateFolderNestsUnderRoot() {
        val root = dao.ensureRootGroup()
        assertNull(root.parentGroupUuid)
        assertEquals(SecurityVaultDao.DEFAULT_ROOT_NAME, root.name)

        // Calling again must reuse the same canonical root
        val rootAgain = dao.ensureRootGroup("Other")
        assertEquals(root.groupUuid, rootAgain.groupUuid)

        val work = dao.createFolder("  Work  ", null)
        assertNotNull(work)
        assertEquals("Work", work.name)
        assertEquals(root.groupUuid, work.parentGroupUuid)

        val banking = dao.createFolder("Banking", work.groupUuid)
        assertNotNull(banking)
        assertEquals(work.groupUuid, banking.parentGroupUuid)

        assertEquals(3, dao.getGroupCount())
    }

    @Test
    fun renameGroup_andUpdateEntry_preserveEntriesAndAttachmentsWithoutCascadeWipe() {
        val root = dao.ensureRootGroup()
        val folder = dao.createFolder("Personal", root.groupUuid)!!
        val entry = VaultEntryEntity(
            entryUuid = "entry-1",
            groupUuid = folder.groupUuid,
            title = "GitHub",
            username = "alice"
        )
        assertTrue(dao.insertOrUpdateEntry(entry))

        val attachment = VaultAttachmentEntity(
            attachmentUuid = "att-1",
            entryUuid = entry.entryUuid,
            filename = "recovery.txt",
            mimeType = "text/plain",
            dataBlobEncrypted = byteArrayOf(1, 2, 3, 4)
        )
        assertTrue(dao.insertOrUpdateAttachment(attachment))

        // Renaming or updating group via insertOrUpdateGroup must NOT cascade-delete child entries/attachments.
        assertTrue(dao.renameGroup(folder.groupUuid, "Accounts"))
        assertTrue(dao.insertOrUpdateGroup(folder.copy(name = "AccountsUpdated")))
        assertNotNull(dao.getEntry(entry.entryUuid))
        assertEquals(1, dao.getAttachmentsForEntry(entry.entryUuid).size)

        // Updating entry via insertOrUpdateEntry must NOT cascade-delete attachments.
        assertTrue(dao.insertOrUpdateEntry(entry.copy(title = "GitHub Updated")))
        assertEquals("GitHub Updated", dao.getEntry(entry.entryUuid)?.title)
        assertEquals(1, dao.getAttachmentsForEntry(entry.entryUuid).size)
    }

    @Test
    fun moveItems_supportsMovingIntoAndOut_whileRejectingCyclesAndRootMove() {
        val root = dao.ensureRootGroup()
        val work = dao.createFolder("Work", root.groupUuid)!!
        val finance = dao.createFolder("Finance", work.groupUuid)!!
        val personal = dao.createFolder("Personal", root.groupUuid)!!

        val e1 = VaultEntryEntity("e1", root.groupUuid, "Root Entry")
        val e2 = VaultEntryEntity("e2", finance.groupUuid, "Bank Login")
        assertTrue(dao.insertOrUpdateEntry(e1))
        assertTrue(dao.insertOrUpdateEntry(e2))

        // Move root entry + personal folder INTO work
        assertTrue(dao.moveItems(setOf("e1"), setOf(personal.groupUuid), work.groupUuid))
        assertEquals(work.groupUuid, dao.getEntry("e1")?.groupUuid)
        assertEquals(work.groupUuid, dao.getGroup(personal.groupUuid)?.parentGroupUuid)

        // Move entry OUT of deep subfolder back up to root
        assertTrue(dao.moveItems(setOf("e2"), emptySet(), root.groupUuid))
        assertEquals(root.groupUuid, dao.getEntry("e2")?.groupUuid)

        // Cycle protection: cannot move "Work" into itself or its descendant "Finance" or "Personal"
        assertFalse(dao.moveItems(emptySet(), setOf(work.groupUuid), work.groupUuid))
        assertFalse(dao.moveItems(emptySet(), setOf(work.groupUuid), finance.groupUuid))
        assertFalse(dao.moveItems(emptySet(), setOf(work.groupUuid), personal.groupUuid))
        assertEquals(root.groupUuid, dao.getGroup(work.groupUuid)?.parentGroupUuid)

        // Root protection: cannot move canonical root into a child folder
        assertFalse(dao.moveItems(emptySet(), setOf(root.groupUuid), personal.groupUuid))
        assertNull(dao.getGroup(root.groupUuid)?.parentGroupUuid)
    }

    @Test
    fun deleteItems_recursivelyDeletesSubfoldersEntriesAndOffloadedBinFiles() {
        val root = dao.ensureRootGroup()
        val work = dao.createFolder("Work", root.groupUuid)!!
        val nested = dao.createFolder("Nested", work.groupUuid)!!
        val keepFolder = dao.createFolder("Keep", root.groupUuid)!!

        val nestedEntry = VaultEntryEntity("e-nested", nested.groupUuid, "Nested Secret")
        val keepEntry = VaultEntryEntity("e-keep", keepFolder.groupUuid, "Keep Secret")
        assertTrue(dao.insertOrUpdateEntry(nestedEntry))
        assertTrue(dao.insertOrUpdateEntry(keepEntry))
        assertTrue(dao.setEntryBookmarked(nestedEntry.entryUuid, true))
        assertTrue(dao.setEntryBookmarked(keepEntry.entryUuid, true))

        // > 128 KB triggers offloaded FILE:<uuid>.bin storage in vault_attachments/
        val largeEncryptedBlob = ByteArray(140 * 1024) { 0x42 }
        val attUuid = "att-large-1"
        assertTrue(
            dao.insertOrUpdateAttachment(
                VaultAttachmentEntity(
                    attachmentUuid = attUuid,
                    entryUuid = nestedEntry.entryUuid,
                    filename = "cert.p12",
                    mimeType = "application/x-pkcs12",
                    dataBlobEncrypted = largeEncryptedBlob
                )
            )
        )
        val offloadedFile = File(File(context.noBackupFilesDir, "vault_attachments"), "$attUuid.bin")
        assertTrue(offloadedFile.exists(), "Expected offloaded .bin file to exist before delete")

        // Delete parent folder "Work" (must recursively delete "Nested", "e-nested", DB attachment, and .bin file)
        assertTrue(dao.deleteItems(emptySet(), setOf(work.groupUuid)))

        assertNull(dao.getGroup(work.groupUuid))
        assertNull(dao.getGroup(nested.groupUuid))
        assertNull(dao.getEntry(nestedEntry.entryUuid))
        assertFalse(nestedEntry.entryUuid in dao.getBookmarkedEntryUuids())
        assertTrue(keepEntry.entryUuid in dao.getBookmarkedEntryUuids())
        assertFalse(offloadedFile.exists(), "Expected offloaded .bin file to be deleted recursively")

        // Unrelated items and canonical root must remain intact
        assertNotNull(dao.getGroup(root.groupUuid))
        assertNotNull(dao.getGroup(keepFolder.groupUuid))
        assertNotNull(dao.getEntry(keepEntry.entryUuid))
    }

    @Test
    fun hierarchyAndBreadcrumbs_matchKeePassDxOrder_andExportToKdbxRoundTrips() {
        val root = dao.ensureRootGroup("MainVault")
        val work = dao.createFolder("Work", root.groupUuid)!!
        val alpha = dao.createFolder("Alpha", root.groupUuid)!!
        val sub = dao.createFolder("Cloud", work.groupUuid)!!
        val entry = VaultEntryEntity("e-cloud", sub.groupUuid, "AWS Console", username = "ops")
        assertTrue(dao.insertOrUpdateEntry(entry))

        val hierarchy = buildVaultFolderHierarchy(dao.getAllGroups(), dao.getAllEntries())
        assertEquals(listOf("MainVault", "Alpha", "Work", "Cloud"), hierarchy.map { it.group.name })
        assertEquals(listOf(0, 1, 1, 2), hierarchy.map { it.depth })
        assertEquals(1, hierarchy.last().directEntryCount)

        val breadcrumbs = buildVaultBreadcrumbPath(sub.groupUuid, dao.getAllGroups())
        assertEquals(listOf("MainVault", "Work", "Cloud"), breadcrumbs.map { it.name })

        // Verify KDBX export retains every moved folder & entry under canonical root
        val exportFile = File(context.cacheDir, "vault_hierarchy_roundtrip.kdbx")
        val password = "test-master-password".toCharArray()
        try {
            val exported = KdbxRepository.exportToUri(context, Uri.fromFile(exportFile), password, null)
            assertTrue(exported)

            val decoded = exportFile.inputStream().use {
                KeePassDatabase.decode(it, KdbxRepository.createCredentials(password, null))
            }
            assertEquals("MainVault", decoded.content.group.name)
            val workOut = decoded.content.group.groups.firstOrNull { it.name == "Work" }
            assertNotNull(workOut)
            val cloudOut = workOut.groups.firstOrNull { it.name == "Cloud" }
            assertNotNull(cloudOut)
            assertEquals("AWS Console", cloudOut.entries.single().fields["Title"]?.content)
        } finally {
            exportFile.delete()
        }
    }

    @Test
    fun bookmarksAreAppLocalAndPreserveOnlyMatchingKdbxEntryUuids() {
        val root = dao.ensureRootGroup()
        val first = VaultEntryEntity("bookmark-1", root.groupUuid, "First")
        val second = VaultEntryEntity("bookmark-2", root.groupUuid, "Second")
        assertTrue(dao.insertOrUpdateEntry(first))
        assertTrue(dao.insertOrUpdateEntry(second))
        assertTrue(dao.setEntryBookmarked(first.entryUuid, true))
        assertTrue(dao.setEntryBookmarked(second.entryUuid, true))
        assertEquals(setOf("bookmark-1", "bookmark-2"), dao.getBookmarkedEntryUuids())

        // KDBX replacement is keyed by entry UUID. Matching bookmarks survive; orphaned ones are pruned.
        val importedFirst = first.copy(title = "First imported")
        val importedThird = VaultEntryEntity("bookmark-3", root.groupUuid, "Third")
        assertTrue(dao.replaceAllWith(listOf(root), listOf(importedFirst, importedThird), emptyList(), allowReplaceExisting = true))
        assertEquals(setOf("bookmark-1"), dao.getBookmarkedEntryUuids())
        assertEquals("First imported", dao.getEntry("bookmark-1")?.title)
        assertNotNull(dao.getEntry("bookmark-3"))
    }

    @Test
    fun missingPreviouslyInitializedDatabaseIsNotReportedAsEmpty() {
        dao.ensureRootGroup()
        assertFalse(dao.isRecoveryRequired())

        SecurityVaultDao.resetInstance()
        val databaseFile = File(context.noBackupFilesDir, SecurityVaultDatabase.DATABASE_NAME)
        databaseFile.delete()
        File(databaseFile.absolutePath + "-wal").delete()
        File(databaseFile.absolutePath + "-shm").delete()

        dao = SecurityVaultDao.getInstance(context)
        assertTrue(dao.isRecoveryRequired())
        assertTrue(dao.getAllGroupsResult() is VaultReadResult.Failure)
        assertTrue(dao.getAllEntriesResult() is VaultReadResult.Failure)

        // Opening the newly created empty database must not erase the recovery-required state.
        assertEquals(0, dao.getEntryCountOrThrow())
        SecurityVaultDao.resetInstance()
        dao = SecurityVaultDao.getInstance(context)
        assertTrue(dao.isRecoveryRequired())
        assertTrue(dao.getAllEntriesResult() is VaultReadResult.Failure)
    }

    @Test
    fun populatedVaultReplacementRequiresExplicitConfirmation() {
        val root = dao.ensureRootGroup()
        val entry = VaultEntryEntity("protected-entry", root.groupUuid, "Keep me")
        assertTrue(dao.insertOrUpdateEntry(entry))

        assertFalse(dao.replaceAllWith(listOf(root), emptyList(), emptyList()))
        assertNotNull(dao.getEntry("protected-entry"))

        assertTrue(dao.replaceAllWith(listOf(root), emptyList(), emptyList(), allowReplaceExisting = true))
        assertNull(dao.getEntry("protected-entry"))
    }

    @Test
    fun kdbxImportRequiresConfirmationAndCanRestorePreImportData() {
        val root = dao.ensureRootGroup()
        val externalEntryUuid = java.util.UUID.randomUUID().toString()
        val localOnlyUuid = java.util.UUID.randomUUID().toString()
        val externalEntry = VaultEntryEntity(externalEntryUuid, root.groupUuid, "External entry")
        assertTrue(dao.insertOrUpdateEntry(externalEntry))

        val exportFile = File(context.cacheDir, "vault_import_confirmation.kdbx")
        val password = "import-confirmation-password".toCharArray()
        try {
            assertTrue(KdbxRepository.exportToUri(context, Uri.fromFile(exportFile), password))
            val localOnly = VaultEntryEntity(localOnlyUuid, root.groupUuid, "Local only")
            assertTrue(dao.insertOrUpdateEntry(localOnly))

            val wrongPassword = "not-the-correct-password".toCharArray()
            try {
                val wrongPasswordResult = KdbxRepository.importFromUri(
                    context, Uri.fromFile(exportFile), wrongPassword
                )
                assertFalse(wrongPasswordResult.success)
                assertNotNull(dao.getEntry(localOnly.entryUuid))
            } finally {
                wrongPassword.fill('\u0000')
            }

            val preview = KdbxRepository.importFromUri(context, Uri.fromFile(exportFile), password)
            assertTrue(preview.requiresConfirmation)
            assertEquals(1, preview.entryCount)
            assertEquals(0, preview.attachmentCount)
            assertEquals(2, preview.existingEntryCount)
            assertEquals(0, preview.existingAttachmentCount)
            assertNotNull(dao.getEntry(localOnly.entryUuid))

            val imported = KdbxRepository.importFromUri(
                context,
                Uri.fromFile(exportFile),
                password,
                allowReplaceExisting = true
            )
            assertTrue(imported.success, imported.errorMessage ?: "Confirmed KDBX import failed")
            assertNotNull(dao.getEntry(externalEntryUuid))
            assertNull(dao.getEntry(localOnlyUuid))
            assertTrue(dao.hasPreImportSnapshot())

            assertTrue(dao.restorePreImportSnapshot())
            assertNotNull(dao.getEntry(localOnlyUuid))
            assertNotNull(dao.getEntry(externalEntryUuid))
        } finally {
            exportFile.delete()
            password.fill('\u0000')
        }
    }

    @Test
    fun failedReplacementRollsBackAndPreservesExistingVaultRecordsAndAttachments() {
        val root = dao.ensureRootGroup()
        val existingUuid = java.util.UUID.randomUUID().toString()
        val attachmentUuid = java.util.UUID.randomUUID().toString()
        val existing = VaultEntryEntity(existingUuid, root.groupUuid, "Keep after rollback")
        assertTrue(dao.insertOrUpdateEntry(existing))

        val originalBlob = ByteArray(128 * 1024 + 1) { 0x11.toByte() }
        val replacementBlob = ByteArray(128 * 1024 + 1) { 0x22.toByte() }
        assertTrue(
            dao.insertOrUpdateAttachment(
                VaultAttachmentEntity(
                    attachmentUuid,
                    existingUuid,
                    "original.bin",
                    "application/octet-stream",
                    originalBlob
                )
            )
        )

        val importedEntryUuid = java.util.UUID.randomUUID().toString()
        val importedEntry = VaultEntryEntity(importedEntryUuid, root.groupUuid, "Replacement entry")
        val invalidAttachment = VaultAttachmentEntity(
            attachmentUuid,
            "missing-entry",
            "replacement.bin",
            "application/octet-stream",
            replacementBlob
        )

        assertFalse(
            dao.replaceAllWith(
                listOf(root),
                listOf(importedEntry),
                listOf(invalidAttachment),
                allowReplaceExisting = true
            )
        )
        assertNotNull(dao.getEntry(existingUuid))
        assertNull(dao.getEntry(importedEntryUuid))
        val restoredAttachment = dao.getAttachment(attachmentUuid)
        assertNotNull(restoredAttachment)
        assertTrue(restoredAttachment!!.dataBlobEncrypted!!.contentEquals(originalBlob))
        assertTrue(dao.hasPreImportSnapshot())
    }

    @Test
    fun confirmedReplacementCreatesRestorablePreImportSnapshot() {
        val root = dao.ensureRootGroup()
        val original = VaultEntryEntity("snapshot-entry", root.groupUuid, "Original")
        assertTrue(dao.insertOrUpdateEntry(original))

        val replacementRoot = root.copy(name = "Replacement")
        val replacement = VaultEntryEntity("replacement-entry", root.groupUuid, "Replacement entry")
        assertTrue(
            dao.replaceAllWith(
                listOf(replacementRoot),
                listOf(replacement),
                emptyList(),
                allowReplaceExisting = true
            )
        )
        assertTrue(dao.hasPreImportSnapshot())
        assertNotNull(dao.getEntry("replacement-entry"))

        assertTrue(dao.restorePreImportSnapshot())
        assertNotNull(dao.getEntry("snapshot-entry"))
        assertNull(dao.getEntry("replacement-entry"))
    }

    @Test
    fun vaultComposeUiDrawables_areAllVectorOrBitmapForPainterResource() {
        // Guard against RotateDrawable/LayerDrawable regressions in Compose painterResource(...)
        val rotateDrawable = ContextCompat.getDrawable(context, R.drawable.ic_arrow_right_rounded)
        assertTrue(
            rotateDrawable is RotateDrawable,
            "ic_arrow_right_rounded is a RotateDrawable; Compose UI must mirror vector ic_arrow_left_rounded instead"
        )

        val vaultUiDrawables = listOf(
            R.drawable.ic_arrow_left_rounded,
            R.drawable.ic_arrow_back,
            R.drawable.ic_close,
            R.drawable.ic_folder,
            R.drawable.ic_setup_check,
            R.drawable.ic_vpn_key,
            R.drawable.ic_plus,
            R.drawable.ic_edit,
            R.drawable.ic_bin_rounded,
            R.drawable.ic_select_all_rounded,
            R.drawable.ic_drive_file_move,
            R.drawable.ic_dpad_up_rounded,
            R.drawable.sym_keyboard_search_lxx,
            R.drawable.ic_link,
            R.drawable.ic_attachment,
            R.drawable.ic_lock
        )
        for (resId in vaultUiDrawables) {
            val drawable = ContextCompat.getDrawable(context, resId)
            val name = context.resources.getResourceEntryName(resId)
            assertNotNull(drawable, "Drawable $name failed to load")
            assertTrue(
                drawable is VectorDrawable || drawable is BitmapDrawable,
                "Drawable $name (${drawable::class.java.simpleName}) is unsupported by Compose painterResource"
            )
        }
    }
}
