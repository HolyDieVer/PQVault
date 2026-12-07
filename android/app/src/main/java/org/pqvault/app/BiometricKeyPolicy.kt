package org.pqvault.app

import android.security.keystore.KeyProperties

/** Nonsecret KeyInfo authorizations; shared by the real Keystore adapter and JVM policy tests. */
data class BiometricKeyPolicy(
    val keySize: Int,
    val purposes: Int,
    val blockModes: List<String>,
    val encryptionPaddings: List<String>,
    val authenticationRequired: Boolean,
    val authenticationType: Int,
    val authenticationDurationSeconds: Int,
    val invalidatedByEnrollment: Boolean,
    val validWhileOnBody: Boolean,
) {
    fun validate() {
        require(keySize == 256 && purposes == (KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT))
        require(blockModes == listOf(KeyProperties.BLOCK_MODE_GCM) && encryptionPaddings == listOf(KeyProperties.ENCRYPTION_PADDING_NONE))
        require(authenticationRequired && authenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG)
        // AOSP Android 11/15 returns 0 for absent AUTH_TIMEOUT; KeyInfo also documents -1.
        // Both denote per-use authorization. A positive timed window is never accepted.
        require(authenticationDurationSeconds in -1..0 && invalidatedByEnrollment)
        require(!validWhileOnBody)
    }

    /** No alias, identifier, key bytes, exception message or arbitrary provider text. */
    fun diagnosticFlags() = "size=$keySize purposes=$purposes gcm=${blockModes == listOf("GCM")} " +
        "noPadding=${encryptionPaddings == listOf("NoPadding")} auth=$authenticationRequired " +
        "authType=$authenticationType duration=$authenticationDurationSeconds " +
        "invalidate=$invalidatedByEnrollment onBody=$validWhileOnBody"
}
