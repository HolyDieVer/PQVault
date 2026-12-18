package org.pqvault.app

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Stores encrypted owner packages only. Supply noBackupFilesDir/pqc in the Android caller. */
class PqcKeyStorage(private val directory: File) {
    /** Verification must freshly authenticate the package and check both expected public fingerprints. */
    fun createVerified(fingerprints: ByteArray, encrypted: ByteArray, verify: (ByteArray) -> Boolean) {
        val target = packageFile(fingerprints)
        validate(encrypted)
        // ATOMIC_MOVE does not promise create-only semantics on every filesystem. Serialize the
        // existence check and publication across all storage instances in this process.
        synchronized(creationGuard) {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("PQC key directory unavailable")
            if (target.exists()) throw IOException("PQC key package already exists")
            val original = encrypted.copyOf()
            val staged = File.createTempFile(".pqkeys-", ".tmp", directory)
            try {
                FileOutputStream(staged).use { output -> output.write(original); output.fd.sync() }
                val readBack = readPackage(staged)
                try {
                    if (!readBack.contentEquals(original)) throw IOException("PQC key write verification failed")
                    if (!verify(readBack)) throw IOException("PQC key authentication failed")
                } finally { readBack.fill(0) }
                // The verifier runs outside any lease guard and may perform native work. Check
                // the complete staged bytes again before making the package discoverable.
                requireExactReadBack(staged, original)
                if (target.exists()) throw IOException("PQC key package already exists")
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                requireExactReadBack(target, original)
            } finally {
                original.fill(0)
                Files.deleteIfExists(staged.toPath())
            }
        }
    }

    /** Fingerprints select a candidate; the native package parser remains the trust boundary. */
    fun read(fingerprints: ByteArray): ByteArray = readPackage(packageFile(fingerprints))

    private fun packageFile(fingerprints: ByteArray): File {
        if (fingerprints.size != FINGERPRINT_BYTES) throw IOException("Invalid PQC fingerprints")
        val name = fingerprints.joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(directory, "$name.pqkeys")
    }

    private fun requireExactReadBack(file: File, expected: ByteArray) {
        val actual = readPackage(file)
        try {
            if (!actual.contentEquals(expected)) throw IOException("PQC key write verification failed")
        } finally { actual.fill(0) }
    }

    private fun readPackage(file: File): ByteArray {
        val bytes = ByteArray(PACKAGE_BYTES)
        try {
            file.inputStream().use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    if (count < 0) throw IOException("Invalid PQC key package length")
                    if (count == 0) {
                        val one = input.read()
                        if (one < 0) throw IOException("Invalid PQC key package length")
                        bytes[offset++] = one.toByte()
                    } else offset += count
                }
                if (input.read() != -1) throw IOException("Invalid PQC key package length")
            }
            validate(bytes)
            return bytes
        } catch (error: Exception) {
            bytes.fill(0)
            throw error
        }
    }

    private fun validate(bytes: ByteArray) {
        if (bytes.size != PACKAGE_BYTES || MAGIC.indices.any { bytes[it] != MAGIC[it] }) {
            throw IOException("Not a PQC key package")
        }
    }

    companion object {
        private const val PACKAGE_BYTES = 320
        private const val FINGERPRINT_BYTES = 64
        private val MAGIC = "PQKEYB01".toByteArray(Charsets.US_ASCII)
        private val creationGuard = Any()
    }
}
