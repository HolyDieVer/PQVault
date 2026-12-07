package org.pqvault.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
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
        var stage = BiometricStage.KeyGeneration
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
            stage = BiometricStage.KeyPolicy
            validate(keyInfo(key))
            stage = BiometricStage.CipherInit
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
            require(cipher.iv.size == 12)
            return BiometricEncryption(id, cipher)
        } catch (error: Exception) { runCatching { store.deleteEntry(alias) }; throw failure(stage, error) }
    }
    override fun decrypt(slot: BiometricSlot): Cipher {
        var stage = BiometricStage.CipherInit
        try {
            val key = store().getKey(alias(slot.keyId), null) as? SecretKey
                ?: throw BiometricFailure(stage, BiometricProblem.MissingKey)
            stage = BiometricStage.KeyPolicy
            validate(keyInfo(key))
            stage = BiometricStage.CipherInit
            return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, slot.iv)) }
        } catch (error: Exception) { throw failure(stage, error) }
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
            val policy = policy(info)
            try { policy.validate() }
            catch (error: IllegalArgumentException) {
                throw BiometricFailure(BiometricStage.KeyPolicy, BiometricProblem.Policy, error, policy = policy)
            }
        }
        internal fun policy(info: KeyInfo) = BiometricKeyPolicy(info.keySize, info.purposes,
            info.blockModes.toList(), info.encryptionPaddings.toList(), info.isUserAuthenticationRequired,
            info.userAuthenticationType, info.userAuthenticationValidityDurationSeconds,
            info.isInvalidatedByBiometricEnrollment, info.isUserAuthenticationValidWhileOnBody)
        private fun failure(stage: BiometricStage, error: Exception) = if (error is KeyPermanentlyInvalidatedException)
            BiometricFailure(stage, BiometricProblem.InvalidatedKey, error)
        else BiometricFailure.at(stage, error)
    }
}
