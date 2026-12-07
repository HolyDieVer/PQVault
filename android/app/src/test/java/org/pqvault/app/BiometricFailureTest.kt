package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

class BiometricFailureTest {
    @Test fun cancellingEitherFlowHasNoErrorOrRetryAction() {
        val failure = BiometricFailure(BiometricStage.Prompt, BiometricProblem.Cancelled, platformCode = 10)
        assertNull(failure.action(true))
        assertNull(failure.action(false))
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

    @Test fun diagnosticsRetainStageClassCodeAndPolicyWithoutExceptionText() {
        val secret = "synthetic-secret-never-log"
        val policy = BiometricKeyPolicy(256, 3, listOf("GCM"), listOf("NoPadding"), true, 2, 0, true, false)
        val failure = BiometricFailure(BiometricStage.KeyPolicy, BiometricProblem.Policy,
            IllegalArgumentException(secret, IllegalStateException(secret)), platformCode = 7, policy = policy)
        val diagnostic = failure.diagnostic(true)
        assertTrue(diagnostic.contains("stage=KeyPolicy"))
        assertTrue(diagnostic.contains("exception=java.lang.IllegalArgumentException"))
        assertTrue(diagnostic.contains("code=7"))
        assertTrue(diagnostic.contains("duration=0"))
        assertFalse(diagnostic.contains(secret))
    }
}
