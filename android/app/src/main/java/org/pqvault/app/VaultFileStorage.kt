package org.pqvault.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class VaultLocation(val id: String, val name: String, val writable: Boolean = true)

interface DocumentIo {
    fun read(id: String): InputStream
    fun write(id: String, bytes: ByteArray)
}

/** Only encrypted bytes cross this boundary. Providers need not support atomic writes. */
class VaultFileStorage(private val documents: DocumentIo, private val recovery: File) {
    private val expected = mutableMapOf<String, ByteArray>()

    fun open(location: VaultLocation): ByteArray {
        val bytes = readDocument(location.id)
        validate(bytes)
        expected[location.id] = digest(bytes)
        return bytes
    }

    /** Enrollment must not rebase a live session on an unauthenticated provider replacement. */
    fun readForBiometricEnrollment(location: VaultLocation): ByteArray {
        val baseline = expected[location.id] ?: throw IOException("Document has not been opened")
        val bytes = readDocument(location.id)
        validate(bytes)
        if (!MessageDigest.isEqual(baseline, digest(bytes))) throw IOException("Document changed externally")
        return bytes
    }

    fun create(location: VaultLocation, encrypted: ByteArray, continueOperation: () -> Boolean = { true }) {
        check(continueOperation()) { "Operation invalidated" }
        check(location.writable) { "Document is read-only" }
        check(readDocument(location.id).isEmpty()) { "Create target is not empty" }
        check(continueOperation()) { "Operation invalidated" }
        expected[location.id] = digest(byteArrayOf())
        save(location, encrypted, continueOperation)
    }

    fun save(location: VaultLocation, encrypted: ByteArray, continueOperation: () -> Boolean = { true }) {
        check(continueOperation()) { "Operation invalidated" }
        check(location.writable) { "Document is read-only" }
        validate(encrypted)
        val baseline = expected[location.id] ?: throw IOException("Document has not been opened")
        // Keep local encrypted edits even if the provider is offline or has changed.
        writeRecovery(location, "pending", encrypted)
        val previous = readDocument(location.id)
        check(continueOperation()) { "Operation invalidated; encrypted recovery retained" }
        if (!MessageDigest.isEqual(baseline, digest(previous))) throw IOException("Document changed externally")
        // Stage both versions before touching the external provider. All copies are encrypted.
        writeRecovery(location, "previous", previous)
        try {
            check(continueOperation()) { "Operation invalidated" }
            documents.write(location.id, encrypted)
            if (!readDocument(location.id).contentEquals(encrypted)) {
                throw IOException("Document write verification failed")
            }
            check(continueOperation()) { "Operation invalidated; encrypted recovery retained" }
        } catch (error: Exception) {
            // Never roll back automatically: observed bytes may belong to another writer.
            // Keep both encrypted versions for explicit recovery to a different document.
            throw IOException("Document save failed; encrypted recovery retained", error)
        }
        expected[location.id] = digest(encrypted)
        try {
            Files.deleteIfExists(recoveryFile(location, "previous").toPath())
            Files.deleteIfExists(recoveryFile(location, "pending").toPath())
        } catch (error: IOException) {
            throw IOException("Vault saved; encrypted recovery cleanup failed", error)
        }
    }

    fun hasRecovery(location: VaultLocation): Boolean = recoveryFile(location, "pending").isFile

    fun exportRecovery(source: VaultLocation, destination: VaultLocation, continueOperation: () -> Boolean = { true }) {
        val bytes = recoveryFile(source, "pending").inputStream().use(::readBounded)
        validate(bytes)
        check(source.id != destination.id) { "Choose a separate recovery document" }
        create(destination, bytes, continueOperation)
    }

    private fun recoveryFile(location: VaultLocation, version: String): File {
        val key = digest(location.id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(recovery, "$key.$version.pqv")
    }

    private fun writeRecovery(location: VaultLocation, version: String, encrypted: ByteArray) {
        if (!recovery.isDirectory && !recovery.mkdirs()) throw IOException("Recovery directory unavailable")
        val target = recoveryFile(location, version)
        val staged = File(target.path + ".tmp")
        FileOutputStream(staged).use { output -> output.write(encrypted); output.fd.sync() }
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readDocument(id: String) = documents.read(id).use(::readBounded)

    private fun readBounded(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            var count = input.read(buffer)
            if (count == -1) break
            if (count == 0) {
                val one = input.read()
                if (one == -1) break
                buffer[0] = one.toByte(); count = 1
            }
            if (count > MAX_FILE - output.size()) throw IOException("Vault file exceeds size limit")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun validate(bytes: ByteArray) {
        if (bytes.size !in MIN_FILE..MAX_FILE || MAGIC.indices.any { bytes[it] != MAGIC[it] }) {
            throw IOException("Not a PQVault file")
        }
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (header.getShort(8).toInt() != 2 || header.getShort(10).toInt() != 1) {
            throw IOException("Unsupported PQVault format")
        }
        val ciphertextBytes = header.getLong(28)
        if (header.getInt(24) != ENVELOPE_BYTES || ciphertextBytes !in 16L..MAX_CIPHERTEXT.toLong() ||
            BODY_OFFSET.toLong() + ciphertextBytes != bytes.size.toLong()) {
            throw IOException("Invalid PQVault framing")
        }
        if (ENVELOPE_MAGIC.indices.any { bytes[HEADER_BYTES + it] != ENVELOPE_MAGIC[it] } ||
            header.getShort(HEADER_BYTES + 8).toInt() != 1 || header.getShort(HEADER_BYTES + 10).toInt() != 1) {
            throw IOException("Unsupported PQVault envelope")
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        private const val HEADER_BYTES = 68
        private const val ENVELOPE_BYTES = 4565
        private const val BODY_OFFSET = HEADER_BYTES + ENVELOPE_BYTES
        private const val MAX_CIPHERTEXT = 16 * 1024 * 1024 + 16
        private const val MIN_FILE = BODY_OFFSET + 16
        private const val MAX_FILE = BODY_OFFSET + MAX_CIPHERTEXT
        private val MAGIC = byteArrayOf(80, 81, 86, 65, 85, 76, 84, 0)
        private val ENVELOPE_MAGIC = "PQVTRN01".toByteArray(Charsets.US_ASCII)
    }
}
