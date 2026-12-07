package org.pqvault.app

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import javax.crypto.Cipher

interface BiometricPromptAdapter {
    fun authenticate(cipher: Cipher, enrolling: Boolean, onResult: (Cipher?) -> Unit, onError: () -> Unit)
    fun cancel()
}

/** Activity-owned adapter. Cancellation invalidates callbacks before dismissing the platform prompt. */
@RequiresApi(30)
class BiometricPromptController(private val activity: Activity) : BiometricPromptAdapter {
    private var generation = 0L
    private var signal: CancellationSignal? = null

    override fun authenticate(cipher: Cipher, enrolling: Boolean, onResult: (Cipher?) -> Unit, onError: () -> Unit) {
        cancel()
        val request = generation
        val cancellation = CancellationSignal()
        signal = cancellation
        val crypto = BiometricPrompt.CryptoObject(cipher)
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(if (enrolling) "Налаштувати біометрію PQVault" else "Розблокувати PQVault")
            .setSubtitle("Підтвердьте сильною біометрією")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Скасувати", activity.mainExecutor) { _, _ ->
                if (generation == request) { cancel(); onError() }
            }.build()
        try {
            prompt.authenticate(crypto, cancellation, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (generation != request || cancellation.isCanceled) return
                    signal = null; generation++
                    // Both the platform adapter and pure controller reject a substituted/missing cipher.
                    val returned = result.cryptoObject?.cipher
                    if (returned === cipher) onResult(returned) else onError()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (generation != request) return
                    cancel(); onError()
                }
            })
        } catch (_: Exception) { if (generation == request) { cancel(); onError() } }
    }
    override fun cancel() { generation++; signal?.cancel(); signal = null }
}
