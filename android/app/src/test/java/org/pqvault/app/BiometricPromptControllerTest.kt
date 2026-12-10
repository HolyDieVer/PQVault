package org.pqvault.app

import android.app.Activity
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BiometricPromptControllerTest {
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
    }
    private class Fixture : AutoCloseable {
        private val activityController = Robolectric.buildActivity(Activity::class.java).setup()
        val activity: Activity = activityController.get()
        val platform = mock(BiometricPrompt::class.java)
        var callback: BiometricPrompt.AuthenticationCallback? = null
        var signal: CancellationSignal? = null
        var negative: android.content.DialogInterface.OnClickListener? = null
        var current = true
        val original = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        }
        var results = 0
        val failures = mutableListOf<BiometricFailure>()
        val construction = mockConstruction(BiometricPrompt.Builder::class.java) { built, _ ->
            `when`(built.setTitle(any())).thenReturn(built)
            `when`(built.setAllowedAuthenticators(anyInt())).thenReturn(built)
            `when`(built.setNegativeButton(any(), any(), any())).thenAnswer {
                negative = it.getArgument(2); built
            }
            `when`(built.build()).thenReturn(platform)
        }
        init {
            doAnswer {
                signal = it.getArgument(1)
                callback = it.getArgument(3)
                null
            }.`when`(platform).authenticate(any(BiometricPrompt.CryptoObject::class.java), any(), any(), any())
        }
        val controller = BiometricPromptController(activity, Executor { it.run() })
        fun start(enrolling: Boolean = true) = controller.authenticate(original, enrolling, { current },
            { results++ }, { failures += it })
        fun success(cipher: Cipher? = original, includeCrypto: Boolean = true) {
            val result = mock(BiometricPrompt.AuthenticationResult::class.java)
            `when`(result.cryptoObject).thenReturn(if (includeCrypto) cipher?.let(BiometricPrompt::CryptoObject) else null)
            callback!!.onAuthenticationSucceeded(result)
        }
        override fun close() { controller.cancel(); construction.close(); activityController.pause().stop().destroy() }
    }

    @Test fun originalCipherSuccessIsAcceptedOnceAndLateErrorsAreIgnored() {
        Fixture().use { f ->
            f.start(); f.success(); f.success()
            f.callback!!.onAuthenticationError(7, "Synthetic provider text")
            assertEquals(1, f.results)
            assertTrue(f.failures.isEmpty())
        }
    }

    @Test fun wrongAndMissingCryptoObjectsAreRejected() {
        Fixture().use { f ->
            f.start(false); f.success(cipher())
            assertEquals(BiometricProblem.InvalidCipher, f.failures.single().problem)
            f.start(); f.success(includeCrypto = false)
            assertEquals(2, f.failures.size)
            assertEquals(0, f.results)
        }
    }

    @Test fun cancellationInvalidatesSuccessAndErrorBeforeDismissingThePlatformPrompt() {
        Fixture().use { f ->
            f.start(); val signal = f.signal!!; f.controller.cancel()
            assertTrue(signal.isCanceled)
            f.success(); f.callback!!.onAuthenticationError(7, "ignored")
            assertEquals(0, f.results); assertTrue(f.failures.isEmpty())
            f.current = false; f.start()
            assertEquals(1, f.construction.constructed().size)
        }
    }

    @Test fun negativeButtonAndPlatformErrorsPreserveNumericFailureCategories() {
        Fixture().use { f ->
            f.start(); f.negative!!.onClick(null, 0)
            assertEquals(BiometricProblem.Cancelled, f.failures.last().problem)
            f.start(); f.callback!!.onAuthenticationError(9, "Do not expose this text")
            assertEquals(BiometricProblem.PermanentlyLockedOut, f.failures.last().problem)
            assertEquals(9, f.failures.last().platformCode)
            assertEquals(0, f.results)
        }
    }

    @Test fun staleQueuedRequestsNeverCreateAPrompt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val queue = mutableListOf<Runnable>()
        var current = true
        val controller = BiometricPromptController(activity.get(), Executor { queue += it })
        try {
            controller.authenticate(cipher(), false, { current }, { fail("Stale result") }, { fail("Stale error") })
            current = false
            queue.removeAt(0).run()
            controller.cancel()
            queue.forEach(Runnable::run)
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun providerExceptionIsReportedOnlyForTheCurrentRequest() {
        Fixture().use { f ->
            doThrow(IllegalStateException("synthetic platform failure")).`when`(f.platform)
                .authenticate(any(BiometricPrompt.CryptoObject::class.java), any(), any(), any())
            f.start()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(BiometricStage.Prompt, f.failures.single().stage)
            assertEquals(0, f.results)
        }
    }
}
