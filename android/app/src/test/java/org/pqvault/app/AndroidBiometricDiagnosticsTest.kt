package org.pqvault.app

import android.security.KeyStoreException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class AndroidBiometricDiagnosticsTest {
    @Test @Config(sdk = [33]) fun publicKeystoreCategoryIsReportedWithoutProviderText() {
        val cause = org.mockito.Mockito.mock(KeyStoreException::class.java)
        org.mockito.Mockito.`when`(cause.numericErrorCode).thenReturn(4)
        val failure = BiometricFailure(BiometricStage.KeyGeneration, cause = IllegalStateException("synthetic secret", cause))
        val diagnostic = AndroidBiometricDiagnostics.format(failure, true)
        assertTrue(diagnostic.contains("keystoreException=android.security.KeyStoreException"))
        assertTrue(diagnostic.contains("keystoreCode=${cause.numericErrorCode}"))
        assertFalse(diagnostic.contains("synthetic secret"))
        assertFalse(AndroidBiometricDiagnostics.format(BiometricFailure(BiometricStage.Prompt), false).contains("keystoreCode=4"))
    }
    @Test @Config(sdk = [30]) fun olderAndroidKeepsNumericKeystoreApiIsolated() {
        val text = AndroidBiometricDiagnostics.format(BiometricFailure(BiometricStage.Prompt, cause = Exception("secret")), false)
        assertTrue(text.contains("keystoreCode=none"))
        assertFalse(text.contains("secret"))
    }
}
