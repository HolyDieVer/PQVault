package org.pqvault.app

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import javax.crypto.Cipher

interface BiometricPromptAdapter {
    fun authenticate(cipher: Cipher, enrolling: Boolean, isCurrent: () -> Boolean, onResult: (Cipher?) -> Unit, onError: (BiometricFailure) -> Unit)
    fun cancel()
}

/** Activity-owned adapter. Cancellation invalidates callbacks before dismissing the platform prompt. */
@RequiresApi(30)
class BiometricPromptController(private val activity: Activity,
    private val executor: java.util.concurrent.Executor = BiometricPlatformWork.executor) : BiometricPromptAdapter {
    private val guard = Any()
    private var generation = 0L
    private var signal: CancellationSignal? = null

    override fun authenticate(cipher: Cipher, enrolling: Boolean, isCurrent: () -> Boolean, onResult: (Cipher?) -> Unit, onError: (BiometricFailure) -> Unit) {
        cancel()
        val cancellation = CancellationSignal()
        if (!isCurrent()) return
        val request = synchronized(guard) {
            signal = cancellation
            generation
        }
        fun valid() = synchronized(guard) { generation == request && signal === cancellation } && isCurrent()
        val crypto = BiometricPrompt.CryptoObject(cipher)
        executor.execute {
            if (!valid()) return@execute
            try {
                val prompt = BiometricPrompt.Builder(activity)
                    .setTitle(if (enrolling) "Увімкнути біометрію" else "Розблокувати PQVault")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButton("Скасувати", activity.mainExecutor) { _, _ ->
                        if (valid()) { cancel(); onError(BiometricFailure(BiometricStage.Prompt, BiometricProblem.Cancelled)) }
                    }.build()
                if (!valid()) return@execute
                prompt.authenticate(crypto, cancellation, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (!valid()) return
                        val accepted = synchronized(guard) {
                            if (generation != request || signal !== cancellation) false
                            else { signal = null; generation++; true }
                        }
                        if (!accepted || !isCurrent()) return
                        // The original Cipher identifies the auth-bound operation; the
                        // controller must still execute its real authorized doFinal.
                        val returned = result.cryptoObject?.cipher
                        if (returned === cipher) onResult(returned)
                        else onError(BiometricFailure(BiometricStage.Prompt, BiometricProblem.InvalidCipher))
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (!valid()) return
                        cancel(); onError(platformFailure(errorCode))
                    }
                })
            } catch (error: Exception) {
                activity.mainExecutor.execute { if (valid()) { cancel(); onError(BiometricFailure.at(BiometricStage.Prompt, error)) } }
            }
        }
    }

    private fun platformFailure(code: Int): BiometricFailure {
        val problem = when (code) {
            BiometricPrompt.BIOMETRIC_ERROR_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED -> BiometricProblem.Cancelled
            BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
            BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS -> BiometricProblem.Unavailable
            BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> BiometricProblem.LockedOut
            else -> BiometricProblem.Failed
        }
        return BiometricFailure(BiometricStage.Prompt, problem, platformCode = code)
    }

    override fun cancel() {
        val previous = synchronized(guard) { generation++; signal.also { signal = null } }
        // CancellationSignal.cancel may synchronously call Binder; never run it on lifecycle/Main.
        if (previous != null) executor.execute { runCatching { previous.cancel() } }
    }
}
