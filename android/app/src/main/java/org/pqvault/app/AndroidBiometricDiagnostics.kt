package org.pqvault.app

import android.os.Build
import android.security.KeyStoreException
import androidx.annotation.RequiresApi

/** Only public numeric/class metadata crosses into logcat; API33 code stays isolated. */
internal object AndroidBiometricDiagnostics {
    fun format(failure: BiometricFailure, enrolling: Boolean): String {
        val keystore = if (Build.VERSION.SDK_INT >= 33) Api33.keystoreCause(failure.cause) else null
        return failure.diagnostic(enrolling, keystore)
    }

    @RequiresApi(33)
    private object Api33 {
        fun keystoreCause(error: Throwable?) = BiometricDiagnosticCause.find(error) { candidate ->
            (candidate as? KeyStoreException)?.numericErrorCode
        }
    }
}
