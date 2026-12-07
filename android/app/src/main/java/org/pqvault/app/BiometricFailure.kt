package org.pqvault.app

import android.hardware.biometrics.BiometricPrompt

enum class BiometricStage {
    FileRead, MasterVerification, MaterialValidation, KeyGeneration, KeyPolicy, CipherInit,
    SlotRead, ContextValidation, Prompt, Aad, Encrypt, SlotWrite, Decrypt, NativeOpen, Snapshot, Disable,
}
enum class BiometricProblem { Failed, Cancelled, Unavailable, LockedOut, PermanentlyLockedOut, MissingKey, InvalidatedKey, Policy, InvalidCipher }
enum class BiometricAction { RetryEnrollment, RetryBiometric, UseMaster, CheckFile, EnableBiometrics, Wait, UnlockPhone }

/** Bounded traversal carries only class identity and a public numeric category. */
internal object BiometricDiagnosticCause {
    data class Info(val exceptionClass: String, val numericCode: Int)
    fun find(error: Throwable?, codeOf: (Throwable) -> Int?): Info? {
        var current = error
        repeat(8) {
            val candidate = current ?: return null
            val code = runCatching { codeOf(candidate) }.getOrNull()
            if (code != null) return Info(candidate.javaClass.name, code)
            current = runCatching { candidate.cause }.getOrNull()
        }
        return null
    }
}

/** Errors carry only control context. UI and diagnostics never use raw platform/native messages. */
class BiometricFailure(
    val stage: BiometricStage,
    val problem: BiometricProblem = BiometricProblem.Failed,
    cause: Throwable? = null,
    val platformCode: Int? = null,
    val policy: BiometricKeyPolicy? = null,
) : IllegalStateException(null, cause) {
    fun action(enrolling: Boolean): BiometricAction? = when {
        problem == BiometricProblem.Cancelled -> null
        problem == BiometricProblem.Unavailable -> if (enrolling) BiometricAction.EnableBiometrics else BiometricAction.UseMaster
        problem == BiometricProblem.PermanentlyLockedOut -> BiometricAction.UnlockPhone
        problem == BiometricProblem.LockedOut -> BiometricAction.Wait
        stage == BiometricStage.FileRead -> BiometricAction.CheckFile
        enrolling -> BiometricAction.RetryEnrollment
        problem in listOf(BiometricProblem.MissingKey, BiometricProblem.InvalidatedKey, BiometricProblem.Policy) -> BiometricAction.UseMaster
        stage == BiometricStage.Prompt -> BiometricAction.RetryBiometric
        else -> BiometricAction.UseMaster
    }

    fun userMessage(enrolling: Boolean): String? = when (action(enrolling)) {
        null -> null
        BiometricAction.EnableBiometrics -> "Увімкніть біометрію в налаштуваннях телефона."
        BiometricAction.Wait -> "Біометрія тимчасово заблокована. Спробуйте пізніше."
        BiometricAction.UnlockPhone -> "Розблокуйте телефон кодом і спробуйте біометрію знову."
        BiometricAction.CheckFile -> "Не вдалося прочитати базу. Перевірте доступ до файла."
        BiometricAction.UseMaster -> "Введіть майстер-пароль. Біометрію можна налаштувати знову."
        BiometricAction.RetryBiometric -> "Спробуйте біометрію ще раз або введіть майстер-пароль."
        BiometricAction.RetryEnrollment -> when (stage) {
            BiometricStage.MasterVerification -> "Не вдалося перевірити майстер-пароль. Спробуйте ще раз."
            BiometricStage.Prompt -> "Не вдалося підтвердити біометрію. Спробуйте ще раз."
            BiometricStage.Aad, BiometricStage.Encrypt, BiometricStage.SlotWrite -> "Не вдалося зберегти біометричний доступ. Спробуйте ще раз."
            else -> "Не вдалося налаштувати біометрію. Спробуйте ще раз."
        }
    }

    internal fun diagnostic(enrolling: Boolean, keystore: BiometricDiagnosticCause.Info? = null) = "operation=${if (enrolling) "enroll" else "unlock"} stage=${stage.name} " +
        "problem=${problem.name} exception=${cause?.javaClass?.name ?: "none"} promptCode=${platformCode ?: "none"} " +
        "keystoreException=${keystore?.exceptionClass ?: "none"} keystoreCode=${keystore?.numericCode ?: "none"}" +
        (policy?.let { " " + it.diagnosticFlags() } ?: "")

    companion object {
        fun at(stage: BiometricStage, error: Throwable) = error as? BiometricFailure ?: BiometricFailure(stage, cause = error)
        fun prompt(code: Int): BiometricFailure {
            val problem = when (code) {
                BiometricPrompt.BIOMETRIC_ERROR_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED -> BiometricProblem.Cancelled
                BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS -> BiometricProblem.Unavailable
                BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT -> BiometricProblem.LockedOut
                BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> BiometricProblem.PermanentlyLockedOut
                else -> BiometricProblem.Failed
            }
            return BiometricFailure(BiometricStage.Prompt, problem, platformCode = code)
        }
    }
}
