package org.pqvault.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory

/** Provider contract tests: real JCE encryption, with synthetic Android KeyInfo authorizations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BiometricKeystoreAdapterTest {
    private class Fixture : AutoCloseable {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = mock(KeyStore::class.java)
        val generator = mock(KeyGenerator::class.java)
        val factory = mock(SecretKeyFactory::class.java)
        val info = mock(KeyInfo::class.java)
        private val stores = mockStatic(KeyStore::class.java)
        private val generators = mockStatic(KeyGenerator::class.java)
        private val factories = mockStatic(SecretKeyFactory::class.java)
        init {
            stores.`when`<KeyStore> { KeyStore.getInstance("AndroidKeyStore") }.thenReturn(store)
            generators.`when`<KeyGenerator> { KeyGenerator.getInstance("AES", "AndroidKeyStore") }.thenReturn(generator)
            factories.`when`<SecretKeyFactory> { SecretKeyFactory.getInstance("AES", "AndroidKeyStore") }.thenReturn(factory)
            `when`(generator.generateKey()).thenReturn(key)
            `when`(factory.getKeySpec(key, KeyInfo::class.java)).thenReturn(info)
            `when`(info.keySize).thenReturn(256)
            `when`(info.purposes).thenReturn(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            `when`(info.blockModes).thenReturn(arrayOf("GCM"))
            `when`(info.encryptionPaddings).thenReturn(arrayOf("NoPadding"))
            `when`(info.isUserAuthenticationRequired).thenReturn(true)
            `when`(info.userAuthenticationType).thenReturn(KeyProperties.AUTH_BIOMETRIC_STRONG)
            `when`(info.userAuthenticationValidityDurationSeconds).thenReturn(0)
            `when`(info.isInvalidatedByBiometricEnrollment).thenReturn(true)
        }
        override fun close() { factories.close(); generators.close(); stores.close() }
    }

    @Test fun keyGenerationRequestsStrongPerUseAuthenticationAndUsesARandomAlias() {
        Fixture().use { f ->
            val encryption = BiometricKeystore().create()
            val capture = ArgumentCaptor.forClass(java.security.spec.AlgorithmParameterSpec::class.java)
            verify(f.generator).init(capture.capture())
            val spec = capture.value as KeyGenParameterSpec
            assertEquals(BiometricKeystore.alias(encryption.keyId), spec.keystoreAlias)
            assertEquals(256, spec.keySize)
            assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, spec.purposes)
            assertArrayEquals(arrayOf("GCM"), spec.blockModes)
            assertArrayEquals(arrayOf("NoPadding"), spec.encryptionPaddings)
            assertTrue(spec.isRandomizedEncryptionRequired)
            assertTrue(spec.isUserAuthenticationRequired)
            assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, spec.userAuthenticationType)
            assertEquals(0, spec.userAuthenticationValidityDurationSeconds)
            assertTrue(spec.isInvalidatedByBiometricEnrollment)
            assertEquals(12, encryption.cipher.iv.size)
            assertEquals(16, encryption.keyId.size)
        }
    }

    @Test fun decryptionLoadsTheExactAliasChecksPolicyAndUsesTheStoredIv() {
        Fixture().use { f ->
            val encryption = BiometricKeystore().create()
            val context = ByteArray(48) { it.toByte() }
            val header = BiometricSlot.header(encryption.keyId, context, encryption.cipher.iv)
            encryption.cipher.updateAAD(BiometricSlot.aad(header))
            val original = ByteArray(96) { (it + 2).toByte() }
            val slot = BiometricSlot.parse(header + encryption.cipher.doFinal(original))
            val alias = BiometricKeystore.alias(slot.keyId)
            `when`(f.store.getKey(alias, null)).thenReturn(f.key)
            assertSame(f.info, BiometricKeystore().keyInfo(slot.keyId))
            val cipher = BiometricKeystore().decrypt(slot)
            cipher.updateAAD(BiometricSlot.aad(slot.header))
            assertArrayEquals(original, cipher.doFinal(slot.ciphertext))
            BiometricKeystore().delete(slot.keyId)
            verify(f.store).deleteEntry(alias)
        }
    }

    @Test fun missingAndWrongKeyTypesAreRejectedBeforeDecryption() {
        Fixture().use { f ->
            val id = ByteArray(16)
            val slot = BiometricSlot.parse(BiometricSlot.header(id, ByteArray(48), ByteArray(12)) + ByteArray(112))
            val failure = assertThrows(BiometricFailure::class.java) { BiometricKeystore().decrypt(slot) }
            assertEquals(BiometricProblem.MissingKey, failure.problem)
            assertThrows(IllegalStateException::class.java) { BiometricKeystore().keyInfo(id) }
            `when`(f.store.getKey(BiometricKeystore.alias(id), null)).thenReturn(mock(java.security.PrivateKey::class.java))
            assertEquals(BiometricProblem.MissingKey,
                assertThrows(BiometricFailure::class.java) { BiometricKeystore().decrypt(slot) }.problem)
        }
    }

    @Test fun rejectedKeyPolicyDeletesTheNewAliasAndReportsThePolicyStage() {
        Fixture().use { f ->
            `when`(f.info.isUserAuthenticationRequired).thenReturn(false)
            val failure = assertThrows(BiometricFailure::class.java) { BiometricKeystore().create() }
            assertEquals(BiometricStage.KeyPolicy, failure.stage)
            assertEquals(BiometricProblem.Policy, failure.problem)
            assertNotNull(failure.policy)
            verify(f.store).deleteEntry(anyString())
            val id = ByteArray(16)
            `when`(f.store.getKey(BiometricKeystore.alias(id), null)).thenReturn(f.key)
            val slot = BiometricSlot.parse(BiometricSlot.header(id, ByteArray(48), ByteArray(12)) + ByteArray(112))
            assertEquals(BiometricProblem.Policy,
                assertThrows(BiometricFailure::class.java) { BiometricKeystore().decrypt(slot) }.problem)
        }
    }

    @Test fun invalidatedKeyAndGenerationFailuresKeepTheirStageEvenWhenCleanupFails() {
        Fixture().use { f ->
            doAnswer { throw KeyPermanentlyInvalidatedException() }.`when`(f.generator)
                .init(any(java.security.spec.AlgorithmParameterSpec::class.java))
            doThrow(java.security.KeyStoreException("synthetic cleanup failure")).`when`(f.store).deleteEntry(anyString())
            val failure = assertThrows(BiometricFailure::class.java) { BiometricKeystore().create() }
            assertEquals(BiometricProblem.InvalidatedKey, failure.problem)
            assertEquals(BiometricStage.KeyGeneration, failure.stage)
            val id = ByteArray(16)
            doAnswer { throw KeyPermanentlyInvalidatedException() }.`when`(f.store).getKey(BiometricKeystore.alias(id), null)
            val slot = BiometricSlot.parse(BiometricSlot.header(id, ByteArray(48), ByteArray(12)) + ByteArray(112))
            assertEquals(BiometricProblem.InvalidatedKey,
                assertThrows(BiometricFailure::class.java) { BiometricKeystore().decrypt(slot) }.problem)
        }
        Fixture().use { f ->
            `when`(f.generator.generateKey()).thenThrow(IllegalStateException("synthetic failure"))
            assertEquals(BiometricProblem.Failed,
                assertThrows(BiometricFailure::class.java) { BiometricKeystore().create() }.problem)
        }
    }

    @Test fun existingAliasCollisionIsRejectedAndNeverDeletesTheExistingKey() {
        Fixture().use { f ->
            `when`(f.store.containsAlias(anyString())).thenReturn(true)
            assertThrows(IllegalStateException::class.java) { BiometricKeystore().create() }
            verify(f.store, never()).deleteEntry(anyString())
            verify(f.generator, never()).generateKey()
        }
    }

    @Test fun availabilityRequiresStrongBiometricsAndHandlesAbsentOrFailedServices() {
        val context = mock(Context::class.java)
        val manager = mock(BiometricManager::class.java)
        assertFalse(BiometricKeystore.available(context))
        `when`(context.getSystemService(BiometricManager::class.java)).thenReturn(manager)
        `when`(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)).thenReturn(0)
        assertTrue(BiometricKeystore.available(context))
        `when`(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)).thenReturn(12)
        assertFalse(BiometricKeystore.available(context))
        `when`(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)).thenThrow(IllegalStateException())
        assertFalse(BiometricKeystore.available(context))
    }
}
