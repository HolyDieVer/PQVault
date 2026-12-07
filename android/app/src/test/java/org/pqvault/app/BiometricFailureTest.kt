package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

class BiometricFailureTest {
    @Test fun cancellingEitherFlowHasNoErrorOrRetryAction() {
        for (code in listOf(5, 10)) {
            val failure = BiometricFailure.prompt(code)
            assertNull(failure.action(true))
            assertNull(failure.action(false))
        }
    }

    @Test fun failureActionsMatchTheStepAndCurrentFlow() {
        assertEquals(BiometricAction.RetryEnrollment, BiometricFailure(BiometricStage.MasterVerification).action(true))
        assertEquals(BiometricAction.CheckFile, BiometricFailure(BiometricStage.FileRead).action(true))
        assertEquals(BiometricAction.CheckFile, BiometricFailure(BiometricStage.FileRead).action(false))
        assertEquals(BiometricAction.RetryBiometric, BiometricFailure(BiometricStage.Prompt).action(false))
        assertEquals(BiometricAction.UseMaster, BiometricFailure(BiometricStage.Decrypt, BiometricProblem.InvalidatedKey).action(false))
        assertEquals(BiometricAction.UseMaster, BiometricFailure(BiometricStage.CipherInit, BiometricProblem.MissingKey).action(false))
        assertEquals(BiometricAction.EnableBiometrics, BiometricFailure(BiometricStage.Prompt, BiometricProblem.Unavailable).action(true))
        assertEquals(BiometricAction.Wait, BiometricFailure(BiometricStage.Prompt, BiometricProblem.LockedOut).action(true))
    }

    @Test fun permanentPlatformLockoutRequiresPhoneUnlockInsteadOfWaiting() {
        assertEquals(BiometricAction.Wait, BiometricFailure.prompt(7).action(true))
        assertEquals(BiometricAction.Wait, BiometricFailure.prompt(7).action(false))
        assertEquals(BiometricAction.UnlockPhone, BiometricFailure.prompt(9).action(true))
        assertEquals(BiometricAction.UnlockPhone, BiometricFailure.prompt(9).action(false))
    }

    private class CodedException(val code: Int, message: String) : Exception(message) {
        override fun toString(): String = error("Exception text must never be formatted")
    }

    @Test fun nestedKeystoreCategoryRemainsDistinctFromPromptCodeWithoutSecretText() {
        val secret = "synthetic-secret-never-log"
        val inner = CodedException(3, secret)
        val outer = javax.crypto.IllegalBlockSizeException(secret).apply { initCause(inner) }
        val info = BiometricDiagnosticCause.find(outer) { (it as? CodedException)?.code }
        assertNotNull(info)
        assertEquals(3, info!!.numericCode)
        assertEquals(inner.javaClass.name, info.exceptionClass)
        val diagnostic = BiometricFailure(BiometricStage.Encrypt, cause = outer, platformCode = 7).diagnostic(true, info)
        assertTrue(diagnostic.contains("promptCode=7"))
        assertTrue(diagnostic.contains("keystoreCode=3"))
        assertTrue(diagnostic.contains("keystoreException=" + inner.javaClass.name))
        assertFalse(diagnostic.contains(secret))
    }

    @Test fun causeExtractionIsBoundedForDeepAndCyclicExceptions() {
        var deep: Throwable = CodedException(3, "synthetic-secret")
        repeat(8) { deep = IllegalStateException("synthetic-secret", deep) }
        var examined = 0
        assertNull(BiometricDiagnosticCause.find(deep) { examined++; (it as? CodedException)?.code })
        assertEquals(8, examined)
        val first = IllegalStateException("synthetic-secret")
        val second = IllegalStateException("synthetic-secret", first)
        first.initCause(second)
        examined = 0
        assertNull(BiometricDiagnosticCause.find(first) { examined++; null })
        assertEquals(8, examined)
    }

    @Test fun diagnosticsRetainStageClassCodeAndPolicyWithoutExceptionText() {
        val secret = "synthetic-secret-never-log"
        val policy = BiometricKeyPolicy(256, 3, listOf("GCM"), listOf("NoPadding"), true, 2, 0, true, false)
        val failure = BiometricFailure(BiometricStage.KeyPolicy, BiometricProblem.Policy,
            IllegalArgumentException(secret, IllegalStateException(secret)), platformCode = 7, policy = policy)
        val diagnostic = failure.diagnostic(true)
        assertTrue(diagnostic.contains("stage=KeyPolicy"))
        assertTrue(diagnostic.contains("exception=java.lang.IllegalArgumentException"))
        assertTrue(diagnostic.contains("promptCode=7"))
        assertTrue(diagnostic.contains("duration=0"))
        assertFalse(diagnostic.contains(secret))
    }
}
