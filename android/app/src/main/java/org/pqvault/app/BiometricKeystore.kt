package org.pqvault.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/** Constructed only behind an SDK >= 30 gate. No device-credential or weak fallback. */
@RequiresApi(30)
class BiometricKeystore : BiometricKeys {
    override fun create(): BiometricEncryption {
        val id = ByteArray(16).also(SecureRandom()::nextBytes)
        val alias = alias(id)
        val store = store()
        check(!store.containsAlias(alias))
        try {
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
                init(KeyGenParameterSpec.Builder(alias, PURPOSES)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    .setInvalidatedByBiometricEnrollment(true)
                    .build())
            }.generateKey()
            validate(keyInfo(key))
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
            require(cipher.iv.size == 12)
            return BiometricEncryption(id, cipher)
        } catch (error: Exception) { runCatching { store.deleteEntry(alias) }; throw error }
    }
    override fun decrypt(slot: BiometricSlot): Cipher {
        val key = store().getKey(alias(slot.keyId), null) as? SecretKey ?: error("Biometric key missing; master required")
        validate(keyInfo(key))
        return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, slot.iv)) }
    }
    override fun delete(id: ByteArray) = store().deleteEntry(alias(id))

    internal fun keyInfo(id: ByteArray): KeyInfo {
        val key = store().getKey(alias(id), null) as? SecretKey ?: error("Biometric key missing")
        return keyInfo(key)
    }
    private fun keyInfo(key: SecretKey) = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PURPOSES = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        internal fun alias(id: ByteArray) = "pqvault.biometric.v1." + BiometricSlot.keyHex(id)
        private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }
        fun available(context: Context): Boolean = runCatching {
            context.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)
        internal fun validate(info: KeyInfo) {
            require(info.keySize == 256 && info.purposes == PURPOSES)
            require(info.blockModes.contentEquals(arrayOf(KeyProperties.BLOCK_MODE_GCM)))
            require(info.encryptionPaddings.contentEquals(arrayOf(KeyProperties.ENCRYPTION_PADDING_NONE)))
            require(info.isUserAuthenticationRequired && info.userAuthenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG)
            // Builder timeout 0 means per-use; Android KeyInfo exposes that policy as -1.
            require(info.userAuthenticationValidityDurationSeconds == -1 && info.isInvalidatedByBiometricEnrollment)
            require(!info.isUserAuthenticationValidWhileOnBody)
        }
    }
}
