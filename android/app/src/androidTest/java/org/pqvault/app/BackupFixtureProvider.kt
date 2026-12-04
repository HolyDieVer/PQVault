package org.pqvault.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Test APK only. Exposes synthetic ciphertext or empty export targets, never real vaults. */
class BackupFixtureProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("Synthetic-${uri.lastPathSegment}.pqv")) }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (!name.matches(Regex("[a-z0-9-]{1,96}"))) throw FileNotFoundException()
        if (name.startsWith("denied")) throw FileNotFoundException("Synthetic provider unavailable")
        val context = requireNotNull(context)
        val file = File(context.cacheDir, "backup-test-$name.pqv")
        if (!file.exists()) {
            if (name.startsWith("corrupt")) {
                val bytes = context.assets.open("readonly-test.pqv").use { it.readBytes() }
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
                file.writeBytes(bytes)
            } else file.writeBytes(byteArrayOf())
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
