package org.pqvault.app

import org.junit.Assert.assertThrows
import org.junit.Test

class BiometricKeyPolicyTest {
    // AOSP Android 11/15 SecretKeyFactory defaults absent AUTH_TIMEOUT to 0.
    private val perUse = BiometricKeyPolicy(256, 3, listOf("GCM"), listOf("NoPadding"), true, 2, 0, true, false)

    @Test fun aospPerUseKeyCanPassPolicyBeforeTheCryptoObjectPrompt() {
        perUse.validate()
    }

    @Test fun documentedPerUseSentinelRemainsCompatible() {
        perUse.copy(authenticationDurationSeconds = -1).validate()
    }

    @Test fun timedOrUnconstrainedKeysCannotEnableBiometricAccess() {
        for (policy in listOf(perUse.copy(authenticationDurationSeconds = 1),
            perUse.copy(authenticationDurationSeconds = 30), perUse.copy(authenticationDurationSeconds = -2),
            perUse.copy(authenticationRequired = false), perUse.copy(authenticationType = 1),
            perUse.copy(authenticationType = 3), perUse.copy(invalidatedByEnrollment = false),
            perUse.copy(validWhileOnBody = true), perUse.copy(keySize = 128), perUse.copy(purposes = 1),
            perUse.copy(blockModes = listOf("CBC")), perUse.copy(encryptionPaddings = listOf("PKCS7Padding")))) {
            assertThrows(IllegalArgumentException::class.java) { policy.validate() }
        }
    }
}
