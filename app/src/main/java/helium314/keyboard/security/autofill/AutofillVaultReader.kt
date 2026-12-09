// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import helium314.keyboard.security.vault.data.SecurityVaultDatabase
import helium314.keyboard.latin.utils.LogCatcher
import java.io.File
internal data class AutofillCredentialRecord(
    val entryUuid:String,val title:String,val username:String?,val passwordEncrypted:ByteArray?,val urlOrPackage:String?
)
/** Read-only access to the existing vault; never creates or mutates its database. */
internal object AutofillVaultReader {
    private val projection=arrayOf(SecurityVaultDatabase.COLUMN_ENTRY_UUID,SecurityVaultDatabase.COLUMN_ENTRY_TITLE,SecurityVaultDatabase.COLUMN_ENTRY_USERNAME,SecurityVaultDatabase.COLUMN_ENTRY_PASSWORD,SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG)
    fun findMatching(context:Context,packageName:String,webDomain:String?):List<AutofillCredentialRecord> =
        withDb(context){ db ->
            val found=ArrayList<AutofillCredentialRecord>()
            val urlColumn=SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG
            val titleColumn=SecurityVaultDatabase.COLUMN_ENTRY_TITLE
            try {
                db.query(SecurityVaultDatabase.TABLE_ENTRIES,projection,
                    "$urlColumn IS NOT NULL AND TRIM($urlColumn) <> ''",
                    null,null,null,"$titleColumn COLLATE NOCASE ASC"
                ).use { c ->
                    while(c.moveToNext() && found.size<20) {
                        val row=read(c)
                        if(AutofillMatchPolicy.matches(row.urlOrPackage,packageName,webDomain) &&
                            (!row.username.isNullOrBlank()||row.passwordEncrypted!=null)) found.add(row)
                        else row.passwordEncrypted?.fill(0)
                    }
                }
                found
            } catch(t:Throwable) {
                found.forEach{it.passwordEncrypted?.fill(0)}
                throw t
            }
        } ?: emptyList()
    fun findEntry(context:Context,uuid:String,packageName:String,webDomain:String?):AutofillCredentialRecord? =
        withDb(context){ db ->
            db.query(SecurityVaultDatabase.TABLE_ENTRIES,projection,
                SecurityVaultDatabase.COLUMN_ENTRY_UUID + " = ?",arrayOf(uuid),null,null,null,"1"
            ).use { c ->
                if(!c.moveToFirst()) return@withDb null
                val row=read(c)
                if(AutofillMatchPolicy.matches(row.urlOrPackage,packageName,webDomain)) row
                else { row.passwordEncrypted?.fill(0); null }
            }
        }
    private fun read(c:Cursor):AutofillCredentialRecord {
        val pass=c.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_PASSWORD)
        return AutofillCredentialRecord(
            c.getString(c.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_UUID)),
            c.getString(c.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_TITLE)),
            c.getString(c.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_USERNAME)),
            if(c.isNull(pass)) null else c.getBlob(pass),
            c.getString(c.getColumnIndexOrThrow(SecurityVaultDatabase.COLUMN_ENTRY_URL_OR_PKG))
        )
    }
    private inline fun <T> withDb(context:Context,block:(SQLiteDatabase)->T):T? {
        val file=File(context.noBackupFilesDir,SecurityVaultDatabase.DATABASE_NAME)
        if(!file.isFile) return null
        var db:SQLiteDatabase?=null
        return try {
            val opened=SQLiteDatabase.openDatabase(file.absolutePath,null,SQLiteDatabase.OPEN_READONLY)
            db=opened
            block(opened)
        } catch(t:Throwable) {
            LogCatcher.w("VianAutofillVault","Read-only vault lookup failed (" + t.javaClass.simpleName + ")")
            null
        } finally { runCatching { db?.close() } }
    }
}
