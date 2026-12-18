package org.pqvault.app

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.InputStream

class AndroidDocumentIo(private val application: Application) : DocumentIo {
    private val resolver = application.contentResolver
    private val legacy = AtomicFile(File(application.filesDir, "vault.pqv"))

    fun legacyLocation(): VaultLocation? =
        if (legacy.baseFile.exists() || File(legacy.baseFile.path + ".bak").exists())
            VaultLocation(LEGACY, "База у внутрішньому сховищі") else null

    fun location(uri: Uri): VaultLocation {
        require(uri.scheme == "content") { "Use Android document selection" }
        val writable = application.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            (if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        // Some providers grant access only for the current Activity lifetime.
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.take(256) else null
        } ?: "База.pqv"
        return VaultLocation(uri.toString(), name, writable)
    }

    override fun read(id: String): InputStream =
        if (id == LEGACY) legacy.openRead()
        else resolver.openInputStream(id.toUri()) ?: throw IOException("Cannot read selected document")

    override fun write(id: String, bytes: ByteArray) {
        if (id == LEGACY) {
            val output = legacy.startWrite()
            try { output.write(bytes); legacy.finishWrite(output) }
            catch (error: Exception) { legacy.failWrite(output); throw error }
        } else {
            // Explicit truncation avoids retaining old ciphertext when a vault shrinks.
            val output = resolver.openOutputStream(id.toUri(), "rwt")
                ?: throw IOException("Cannot write selected document")
            output.use { it.write(bytes); it.flush() }
        }
    }

    companion object { private const val LEGACY = "pqvault:legacy" }
}
