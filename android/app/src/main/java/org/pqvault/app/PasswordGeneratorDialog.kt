package org.pqvault.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlin.math.roundToInt

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PasswordGeneratorDialog(state: VaultUiState, vault: VaultViewModel, onUse: (ByteArray) -> Unit) {
    val options = state.generatorOptions
    val validation = options.validationError()
    DisposableEffect(vault) { onDispose { vault.closeGenerator() } }
    Dialog(onDismissRequest = { vault.closeGenerator() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(modifier = Modifier.enterMotion(Unit).animateContentSize(tween(160)), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().widthIn(max = 560.dp).heightIn(max = 720.dp)
                .verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Генератор паролів", style = MaterialTheme.typography.headlineSmall)
                Text("Довжина: ${options.length}", style = MaterialTheme.typography.titleMedium)
                Slider(value = options.length.toFloat(),
                    onValueChange = { vault.setGeneratorOptions(options.copy(length = it.roundToInt().coerceIn(1, 30))) },
                    valueRange = 1f..30f, steps = 28,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Довжина пароля" })
                CharacterSwitch("Малі літери (a–z)", options.lowercase) { vault.setGeneratorOptions(options.copy(lowercase = it)) }
                CharacterSwitch("Великі літери (A–Z)", options.uppercase) { vault.setGeneratorOptions(options.copy(uppercase = it)) }
                CharacterSwitch("Цифри (0–9)", options.digits) { vault.setGeneratorOptions(options.copy(digits = it)) }
                CharacterSwitch("Спецсимволи", options.special) { vault.setGeneratorOptions(options.copy(special = it)) }
                Text("Короткі паролі легше вгадати. Обирайте більшу довжину, якщо сервіс це дозволяє.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                (validation ?: state.generatorError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                state.generated?.let { bytes ->
                    Text(bytes.toString(Charsets.UTF_8), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleMedium)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { vault.generatePassword() }, enabled = validation == null && !state.generatorBusy,
                        modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (state.generatorBusy) "Генеруємо…" else "Згенерувати")
                    }
                    Button(onClick = { vault.useGeneratedPassword(onUse) }, enabled = state.generated != null && !state.generatorBusy,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Використати пароль") }
                    CompactIconAction("Скопіювати", R.drawable.pq_icon_copy, enabled = state.generated != null && !state.generatorBusy) { vault.copyGeneratedPassword() }
                }
                Text("Спроба очистити буфер обміну через 30 секунд; у фоні Android може відкласти очищення.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { vault.closeGenerator() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрити") }
            }
        }
    }
}

@Composable
private fun CharacterSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
