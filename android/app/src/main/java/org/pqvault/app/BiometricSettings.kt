package org.pqvault.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun BiometricSettings(state: VaultUiState, vault: VaultViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Біометричний доступ", style = MaterialTheme.typography.titleMedium)
        Text("Лише на цьому пристрої. Майстер-пароль потрібен для відновлення, перенесення бази та повторного налаштування після додавання відбитків.",
            style = MaterialTheme.typography.bodySmall)
        if (!state.biometricAvailable) Text("Потрібні Android 11 або новіший і доступна сильна біометрія.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = vault::openBiometricSettings, enabled = state.biometricAvailable && !state.busy,
            modifier = Modifier.heightIn(min = 48.dp).testTag("biometric-settings")) {
            Text(if (state.biometricEnabled) "Налаштувати біометрію повторно" else "Увімкнути біометрію")
        }
        if (state.biometricEnabled) TextButton(onClick = vault::disableBiometric, enabled = !state.busy,
            modifier = Modifier.heightIn(min = 48.dp).testTag("biometric-disable")) { Text("Вимкнути біометрію") }
        HorizontalDivider()
    }
    if (state.biometricSettingsOpen) key(state.inputRevision) { BiometricMasterDialog(vault) }
}

@Composable
private fun BiometricMasterDialog(vault: VaultViewModel) {
    // Deliberately not saveable; disposal on lock/background/rotation clears platform UI input.
    var password by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { password = "" } }
    fun close() { password = ""; vault.closeBiometricSettings() }
    AlertDialog(onDismissRequest = ::close,
        title = { Text("Підтвердьте майстер-пароль") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Введіть майстер-пароль заново, а потім підтвердьте біометрію. Усі зареєстровані сильні біометричні дані можуть відкрити цю базу.")
                OutlinedTextField(password, { password = it }, label = { Text("Майстер-пароль") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("biometric-master"),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(onClick = {
            val bytes = password.toByteArray(Charsets.UTF_8)
            password = ""; vault.enrollBiometric(bytes)
        }, enabled = password.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Продовжити") } },
        dismissButton = { TextButton(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp)) { Text("Скасувати") } })
}
