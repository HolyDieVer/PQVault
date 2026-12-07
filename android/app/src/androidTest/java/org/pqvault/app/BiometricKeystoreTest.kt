package org.pqvault.app

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Compiled automatically; execution and interactive acceptance remain device-owned. */
class BiometricKeystoreTest {
    private fun supported() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        assumeTrue(BiometricKeystore.available(InstrumentationRegistry.getInstrumentation().targetContext))
    }
    @Test fun productionKeyInfoRequiresStrongPerUseAndEnrollmentInvalidation() {
        supported()
        val keys = BiometricKeystore(); val encryption = keys.create()
        try {
            val info = keys.keyInfo(encryption.keyId)
            BiometricKeystore.validate(info)
            assertTrue(info.userAuthenticationValidityDurationSeconds in -1..0)
            assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType)
            assertTrue(info.isInvalidatedByBiometricEnrollment)
            assertTrue(info.isUserAuthenticationRequired)
            assertEquals(256, info.keySize)
            assertEquals(12, encryption.cipher.iv.size)
        } finally { keys.delete(encryption.keyId) }
    }
    @Test fun skippedPromptAndFakeSuccessCannotEncryptOrPublishMaterial() {
        supported()
        val application = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(application.noBackupFilesDir, "biometric-test-${System.nanoTime()}")
        val slots = BiometricSlotStorage(directory)
        val context = ByteArray(48) { it.toByte() }
        val material = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN).put("PQBIOKEY".toByteArray())
            .putShort(1).putShort(1).putShort(1).putShort(1).put(context).put(ByteArray(32) { 9 }).array()
        var opens = 0
        val native = object : BiometricNative {
            override fun enroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray { password.fill(0); return material }
            override fun unlock(data: ByteArray, material: ByteArray): Long { opens++; return 1 }
            override fun close(handle: Long) = Unit
        }
        val controller = BiometricUnlock(slots, BiometricKeystore(), native)
        val request = controller.begin("test-only", byteArrayOf(1)) { true }
        try {
            val cipher = controller.prepareEnrollment(request, 1, context)
            // Supplying the expected Cipher mimics a forged success callback, but no prompt
            // authorized this real Android Keystore encryption operation.
            assertThrows(Exception::class.java) { controller.completeEnrollment(request, cipher) }
            assertNull(slots.read("test-only")); assertEquals(0, opens)
            assertTrue(material.all { it == 0.toByte() })
        } finally { controller.cancel(); directory.deleteRecursively() }
    }
    @Test fun replacedUnconstrainedAliasIsRejectedByPolicyAndCannotDecryptPriorCiphertext() {
        supported()
        val id = ByteArray(16) { (it + 37).toByte() }
        val alias = BiometricKeystore.alias(id)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun replace(): SecretKey {
            store.deleteEntry(alias)
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
        try {
            // Synthetic unprompted fixture only; this does not claim successful strong-biometric auth.
            val first = replace()
            val encryption = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, first) }
            val header = BiometricSlot.header(id, ByteArray(48), encryption.iv)
            encryption.updateAAD(BiometricSlot.aad(header))
            val ciphertext = encryption.doFinal(ByteArray(96))
            val replacement = replace()
            val slot = BiometricSlot.parse(header + ciphertext)
            assertThrows(Exception::class.java) { BiometricKeystore().decrypt(slot) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, replacement, GCMParameterSpec(128, slot.iv))
                updateAAD(BiometricSlot.aad(header))
            }
            assertThrows(Exception::class.java) { cipher.doFinal(ciphertext) }
        } finally { store.deleteEntry(alias) }
    }
}
