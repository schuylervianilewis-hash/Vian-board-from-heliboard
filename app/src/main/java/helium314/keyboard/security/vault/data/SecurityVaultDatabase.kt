// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.vault.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import helium314.keyboard.latin.utils.LogCatcher
import java.io.File

/**
 * SQLite Database for the Security Vault sandbox.
 * Stored explicitly in context.noBackupFilesDir to prevent sensitive credentials
 * from ever being uploaded to cloud backups or external backup agents.
 */
class SecurityVaultDatabase private constructor(
    context: Context,
    dbPath: String,
    private var recoveryRequiredAfterMissingDb: Boolean
) : SQLiteOpenHelper(context, dbPath, null, DATABASE_VERSION) {

    private val appContext = context.applicationContext

    fun isRecoveryRequired(): Boolean = recoveryRequiredAfterMissingDb

    fun markRecovered() {
        runCatching {
            File(appContext.noBackupFilesDir, RECOVERY_REQUIRED_MARKER_NAME).delete()
            File(appContext.noBackupFilesDir, INITIALIZED_MARKER_NAME).writeText("initialized")
        }.onFailure {
            LogCatcher.log('W', TAG, "Could not update Security Vault recovery markers: ${it.message}")
        }
        recoveryRequiredAfterMissingDb =
            File(appContext.noBackupFilesDir, RECOVERY_REQUIRED_MARKER_NAME).exists()
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_TABLE_GROUPS)
        db.execSQL(CREATE_TABLE_ENTRIES)
        db.execSQL(CREATE_TABLE_ATTACHMENTS)
        db.execSQL(CREATE_TABLE_BOOKMARKS)
        db.execSQL(CREATE_INDEX_ENTRIES_GROUP)
        db.execSQL(CREATE_INDEX_ENTRIES_URL_PKG)
        db.execSQL(CREATE_INDEX_ENTRIES_UPDATED)
        db.execSQL(CREATE_INDEX_ATTACHMENTS_ENTRY)
        runCatching {
            File(appContext.noBackupFilesDir, INITIALIZED_MARKER_NAME).writeText("initialized")
        }.onFailure {
            LogCatcher.log('W', TAG, "Could not write Security Vault initialization marker: ${it.message}")
        }
        LogCatcher.log('I', TAG, "Security Vault sandbox database created successfully")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        LogCatcher.log('I', TAG, "Upgrading Security Vault database from version $oldVersion to $newVersion")
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE $TABLE_ENTRIES ADD COLUMN $COLUMN_ENTRY_CUSTOM_FIELDS TEXT")
                LogCatcher.log('I', TAG, "Successfully added $COLUMN_ENTRY_CUSTOM_FIELDS column to $TABLE_ENTRIES")
            } catch (t: Throwable) {
                LogCatcher.log('E', TAG, "Failed to alter table $TABLE_ENTRIES for custom_fields_json: ${t.message}", t)
            }
        }
        if (oldVersion < 3) {
            db.execSQL(CREATE_TABLE_BOOKMARKS)
        }
        runCatching {
            File(appContext.noBackupFilesDir, INITIALIZED_MARKER_NAME).writeText("initialized")
        }.onFailure {
            LogCatcher.log('W', TAG, "Could not update Security Vault initialization marker after upgrade: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "SecurityVaultDatabase"
        private const val INITIALIZED_MARKER_NAME = "security_vault_initialized.marker"
        private const val RECOVERY_REQUIRED_MARKER_NAME = "security_vault_recovery_required.marker"
        const val DATABASE_NAME = "security_vault.db"
        const val DATABASE_VERSION = 3

        const val TABLE_BOOKMARKS = "vault_entry_bookmarks"
        const val COLUMN_BOOKMARK_ENTRY_UUID = "entry_uuid"
        const val COLUMN_BOOKMARK_CREATED_AT = "created_at"

        const val TABLE_GROUPS = "vault_groups"
        const val COLUMN_GROUP_UUID = "group_uuid"
        const val COLUMN_PARENT_GROUP_UUID = "parent_group_uuid"
        const val COLUMN_GROUP_NAME = "name"
        const val COLUMN_GROUP_ICON_ID = "icon_id"

        const val TABLE_ENTRIES = "vault_entries"
        const val COLUMN_ENTRY_UUID = "entry_uuid"
        const val COLUMN_ENTRY_GROUP_UUID = "group_uuid"
        const val COLUMN_ENTRY_TITLE = "title"
        const val COLUMN_ENTRY_USERNAME = "username"
        const val COLUMN_ENTRY_PASSWORD = "password_encrypted"
        const val COLUMN_ENTRY_URL_OR_PKG = "url_or_package"
        const val COLUMN_ENTRY_TOTP = "totp_secret_encrypted"
        const val COLUMN_ENTRY_NOTES = "notes_encrypted"
        const val COLUMN_ENTRY_CUSTOM_FIELDS = "custom_fields_json"
        const val COLUMN_ENTRY_UPDATED_AT = "updated_at"

        const val TABLE_ATTACHMENTS = "vault_attachments"
        const val COLUMN_ATTACHMENT_UUID = "attachment_uuid"
        const val COLUMN_ATTACHMENT_ENTRY_UUID = "entry_uuid"
        const val COLUMN_ATTACHMENT_FILENAME = "filename"
        const val COLUMN_ATTACHMENT_MIME_TYPE = "mime_type"
        const val COLUMN_ATTACHMENT_DATA_BLOB = "data_blob_encrypted"

        private const val CREATE_TABLE_GROUPS = """
            CREATE TABLE IF NOT EXISTS $TABLE_GROUPS (
                $COLUMN_GROUP_UUID TEXT PRIMARY KEY NOT NULL,
                $COLUMN_PARENT_GROUP_UUID TEXT,
                $COLUMN_GROUP_NAME TEXT NOT NULL,
                $COLUMN_GROUP_ICON_ID INTEGER DEFAULT 0
            )
        """

        private const val CREATE_TABLE_ENTRIES = """
            CREATE TABLE IF NOT EXISTS $TABLE_ENTRIES (
                $COLUMN_ENTRY_UUID TEXT PRIMARY KEY NOT NULL,
                $COLUMN_ENTRY_GROUP_UUID TEXT NOT NULL,
                $COLUMN_ENTRY_TITLE TEXT NOT NULL,
                $COLUMN_ENTRY_USERNAME TEXT,
                $COLUMN_ENTRY_PASSWORD BLOB,
                $COLUMN_ENTRY_URL_OR_PKG TEXT,
                $COLUMN_ENTRY_TOTP BLOB,
                $COLUMN_ENTRY_NOTES BLOB,
                $COLUMN_ENTRY_CUSTOM_FIELDS TEXT,
                $COLUMN_ENTRY_UPDATED_AT INTEGER NOT NULL,
                FOREIGN KEY ($COLUMN_ENTRY_GROUP_UUID) REFERENCES $TABLE_GROUPS($COLUMN_GROUP_UUID) ON DELETE CASCADE
            )
        """

        private const val CREATE_TABLE_ATTACHMENTS = """
            CREATE TABLE IF NOT EXISTS $TABLE_ATTACHMENTS (
                $COLUMN_ATTACHMENT_UUID TEXT PRIMARY KEY NOT NULL,
                $COLUMN_ATTACHMENT_ENTRY_UUID TEXT NOT NULL,
                $COLUMN_ATTACHMENT_FILENAME TEXT NOT NULL,
                $COLUMN_ATTACHMENT_MIME_TYPE TEXT,
                $COLUMN_ATTACHMENT_DATA_BLOB BLOB,
                FOREIGN KEY ($COLUMN_ATTACHMENT_ENTRY_UUID) REFERENCES $TABLE_ENTRIES($COLUMN_ENTRY_UUID) ON DELETE CASCADE
            )
        """

        // App-only metadata: deliberately no FK, so KDBX replacement can preserve matching UUIDs.
        private const val CREATE_TABLE_BOOKMARKS = """
            CREATE TABLE IF NOT EXISTS $TABLE_BOOKMARKS (
                $COLUMN_BOOKMARK_ENTRY_UUID TEXT PRIMARY KEY NOT NULL,
                $COLUMN_BOOKMARK_CREATED_AT INTEGER NOT NULL
            )
        """

        private const val CREATE_INDEX_ENTRIES_GROUP = """
            CREATE INDEX IF NOT EXISTS idx_vault_entries_group 
            ON $TABLE_ENTRIES ($COLUMN_ENTRY_GROUP_UUID)
        """

        private const val CREATE_INDEX_ENTRIES_URL_PKG = """
            CREATE INDEX IF NOT EXISTS idx_vault_entries_url_or_pkg 
            ON $TABLE_ENTRIES ($COLUMN_ENTRY_URL_OR_PKG)
        """

        private const val CREATE_INDEX_ENTRIES_UPDATED = """
            CREATE INDEX IF NOT EXISTS idx_vault_entries_updated 
            ON $TABLE_ENTRIES ($COLUMN_ENTRY_UPDATED_AT DESC)
        """

        private const val CREATE_INDEX_ATTACHMENTS_ENTRY = """
            CREATE INDEX IF NOT EXISTS idx_vault_attachments_entry 
            ON $TABLE_ATTACHMENTS ($COLUMN_ATTACHMENT_ENTRY_UUID)
        """

        @Volatile
        private var instance: SecurityVaultDatabase? = null

        fun getInstance(context: Context): SecurityVaultDatabase {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val noBackupDir = context.noBackupFilesDir
                    if (!noBackupDir.exists()) {
                        noBackupDir.mkdirs()
                    }
                    val dbFile = File(noBackupDir, DATABASE_NAME)
                    val wasPreviouslyInitialized = File(noBackupDir, INITIALIZED_MARKER_NAME).exists()
                    val recoveryMarker = File(noBackupDir, RECOVERY_REQUIRED_MARKER_NAME)
                    val missingPreviouslyInitializedDb = wasPreviouslyInitialized && !dbFile.exists()
                    if (missingPreviouslyInitializedDb && !recoveryMarker.exists()) {
                        runCatching { recoveryMarker.writeText("recovery-required") }
                            .onFailure {
                                LogCatcher.log('E', TAG, "Could not persist Security Vault recovery marker: ${it.message}", it)
                            }
                    }
                    SecurityVaultDatabase(
                        context.applicationContext,
                        dbFile.absolutePath,
                        recoveryMarker.exists()
                    ).also {
                        instance = it
                    }
                }
            }
        }

        fun resetInstance() {
            synchronized(this) {
                try {
                    instance?.close()
                } catch (_: Throwable) {}
                instance = null
            }
        }
    }
}
