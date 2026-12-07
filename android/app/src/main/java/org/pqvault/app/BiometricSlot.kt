package org.pqvault.app

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Fixed encrypted local format. The header becomes trusted only after GCM doFinal. */
class BiometricSlot private constructor(private val bytes: ByteArray) {
    val keyId: ByteArray get() = bytes.copyOfRange(12, 28)
    val context: ByteArray get() = bytes.copyOfRange(28, 76)
    val iv: ByteArray get() = bytes.copyOfRange(76, 88)
    val header: ByteArray get() = bytes.copyOfRange(0, HEADER_SIZE)
    val ciphertext: ByteArray get() = bytes.copyOfRange(HEADER_SIZE, SIZE)
    fun encode(): ByteArray = bytes.copyOf()

    companion object {
        const val SIZE = 204
        const val HEADER_SIZE = 92
        const val MATERIAL_SIZE = 96
        private val magic = "PQBIOSLT".toByteArray(Charsets.US_ASCII)
        private val materialMagic = "PQBIOKEY".toByteArray(Charsets.US_ASCII)
        private val domain = "pqvault/biometric-slot/v1\u0000".toByteArray(Charsets.US_ASCII)

        fun header(id: ByteArray, context: ByteArray, iv: ByteArray): ByteArray {
            require(id.size == 16 && context.size == 48 && iv.size == 12)
            return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                .put(magic).putShort(1).putShort(1).put(id).put(context).put(iv).putInt(112).array()
        }
        fun aad(header: ByteArray): ByteArray {
            require(header.size == HEADER_SIZE)
            return domain + header
        }
        fun parse(bytes: ByteArray): BiometricSlot {
            require(bytes.size == SIZE)
            require(bytes.copyOfRange(0, 8).contentEquals(magic))
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(input.getShort(8).toInt() == 1 && input.getShort(10).toInt() == 1 && input.getInt(88) == 112)
            return BiometricSlot(bytes.copyOf())
        }
        fun read(input: InputStream): BiometricSlot {
            // One extra byte detects trailing data without reading an unbounded source.
            val bytes = ByteArray(SIZE + 1)
            var count = 0
            while (count < bytes.size) {
                val read = input.read(bytes, count, bytes.size - count)
                if (read < 0) break
                if (read == 0) {
                    val byte = input.read()
                    if (byte < 0) break
                    bytes[count++] = byte.toByte()
                } else count += read
            }
            require(count == SIZE)
            return parse(bytes.copyOf(count))
        }
        fun validateMaterial(material: ByteArray, context: ByteArray) {
            require(material.size == MATERIAL_SIZE && context.size == 48)
            require(material.copyOfRange(0, 8).contentEquals(materialMagic))
            val input = ByteBuffer.wrap(material).order(ByteOrder.LITTLE_ENDIAN)
            require(listOf(8, 10, 12, 14).all { input.getShort(it).toInt() == 1 })
            require(material.copyOfRange(16, 64).contentEquals(context))
        }
        fun keyHex(id: ByteArray): String {
            require(id.size == 16)
            return id.joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}

/** The supplied directory is application.noBackupFilesDir/biometric; only ciphertext is staged. */
interface BiometricSlots {
    fun read(id: String): BiometricSlot?
    fun stage(id: String, encrypted: ByteArray): File
    fun commit(id: String, staging: File)
    fun delete(id: String)
}

class BiometricSlotStorage(private val directory: File) : BiometricSlots {
    fun exists(id: String): Boolean = runCatching { target(id).isFile }.getOrDefault(false)
    override fun read(id: String): BiometricSlot? {
        val file = target(id)
        return if (file.exists()) file.inputStream().use(BiometricSlot::read) else null
    }
    override fun stage(id: String, encrypted: ByteArray): File {
        BiometricSlot.parse(encrypted)
        check(directory.isDirectory || directory.mkdirs())
        val file = File.createTempFile(locator(id) + ".", ".tmp", directory)
        try {
            FileOutputStream(file).use { stream -> stream.write(encrypted); stream.fd.sync() }
            return file
        } catch (error: Exception) { file.delete(); throw error }
    }
    override fun commit(id: String, staging: File) {
        require(staging.parentFile?.canonicalFile == directory.canonicalFile && staging.name.startsWith(locator(id) + "."))
        staging.inputStream().use(BiometricSlot::read)
        Files.move(staging.toPath(), target(id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    override fun delete(id: String) { val file = target(id); check(!file.exists() || file.delete()) }
    private fun target(id: String) = File(directory, locator(id) + ".slot")

    companion object {
        fun locator(id: String): String {
            require(id.length <= 8192)
            val bytes = id.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 8192)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("pqvault/biometric-locator/v1\u0000".toByteArray(Charsets.US_ASCII))
            return digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
