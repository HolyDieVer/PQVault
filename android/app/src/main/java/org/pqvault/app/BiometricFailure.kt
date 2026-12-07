package org.pqvault.app

enum class BiometricStage {
    FileRead, MasterVerification, MaterialValidation, KeyGeneration, KeyPolicy, CipherInit,
    SlotRead, ContextValidation, Prompt, Aad, Encrypt, SlotWrite, Decrypt, NativeOpen, Snapshot, Disable,
}
enum class BiometricProblem { Failed, Cancelled, Unavailable, LockedOut, MissingKey, InvalidatedKey, Policy, InvalidCipher }
enum class BiometricAction { RetryEnrollment, RetryBiometric, UseMaster, CheckFile, EnableBiometrics, Wait }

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

    fun diagnostic(enrolling: Boolean) = "operation=${if (enrolling) "enroll" else "unlock"} stage=${stage.name} " +
        "problem=${problem.name} exception=${cause?.javaClass?.name ?: "none"} code=${platformCode ?: "none"}" +
        (policy?.let { " " + it.diagnosticFlags() } ?: "")

    companion object {
        fun at(stage: BiometricStage, error: Throwable) = error as? BiometricFailure ?: BiometricFailure(stage, cause = error)
    }
}
