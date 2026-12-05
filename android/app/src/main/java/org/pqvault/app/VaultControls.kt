package org.pqvault.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private fun iconResource(id: String) = when (id) {
    "lock" -> R.drawable.pq_icon_lock
    "folder" -> R.drawable.pq_icon_folder
    "file" -> R.drawable.pq_icon_file
    "browser" -> R.drawable.pq_icon_browser
    "mail" -> R.drawable.pq_icon_mail
    "bank" -> R.drawable.pq_icon_bank
    "gamepad" -> R.drawable.pq_icon_gamepad
    "discord" -> R.drawable.pq_icon_discord
    "steam" -> R.drawable.pq_icon_steam
    else -> R.drawable.pq_icon_key
}

@Composable
internal fun VaultIcon(id: String?, group: Boolean = false, description: String? = null) {
    val resolved = VaultIconIds.resolve(id, group)
    val surface = MaterialTheme.colorScheme.surface
    val dark = (surface.red * 0.299f + surface.green * 0.587f + surface.blue * 0.114f) < 0.5f
    Crossfade(resolved, modifier = Modifier.size(24.dp), animationSpec = tween(160), label = "vault icon") { id ->
        val brand = id == "discord" || id == "steam"
        Icon(painterResource(iconResource(id)), description, Modifier.fillMaxSize(),
            tint = if (brand) (if (dark) Color.White else Color.Black) else LocalContentColor.current)
    }
}

@Composable
internal fun CompactIconAction(label: String, resource: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp), interactionSource = interaction) {
        Icon(painterResource(resource), contentDescription = label, modifier = Modifier.size(24.dp).pressMotion(interaction))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IconPicker(iconId: String, group: Boolean = false, enabled: Boolean = true, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val resolved = VaultIconIds.resolve(iconId, group)
    OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).animateContentSize(tween(160))) {
        VaultIcon(resolved)
        Spacer(Modifier.width(8.dp))
        Text("Значок: ${VaultIconIds.labels.getValue(resolved)}")
    }
    if (open) AlertDialog(modifier = Modifier.enterMotion(Unit),
        onDismissRequest = { open = false }, title = { Text("Оберіть значок") },
        text = {
            FlowRow(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((id, label) in VaultIconIds.labels) {
                    OutlinedButton(onClick = { onSelect(id); open = false }, modifier = Modifier.heightIn(min = 48.dp)
                        .semantics { selected = id == resolved }) {
                        VaultIcon(id)
                        Spacer(Modifier.width(8.dp))
                        Text(label)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрити") } })
}

@Composable
internal fun GroupSelector(selectedId: String?, groups: Map<String, GroupView>, enabled: Boolean, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text("Група", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).animateContentSize(tween(160)).semantics { contentDescription = "Обрати групу" }) {
                VaultIcon(groups[selectedId]?.iconId ?: "folder", group = true)
                Spacer(Modifier.width(8.dp))
                Text(groups[selectedId]?.name ?: "Без групи")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                DropdownMenuItem(text = { Text("Без групи") }, onClick = { onSelect(null); expanded = false },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { selected = selectedId == null })
                for (group in groups.values.sortedBy { it.name.lowercase() }) {
                    DropdownMenuItem(text = { Text(group.name) }, leadingIcon = { VaultIcon(group.iconId, group = true) },
                        onClick = { onSelect(group.id); expanded = false }, modifier = Modifier.heightIn(min = 48.dp)
                            .semantics { selected = selectedId == group.id })
                }
            }
        }
    }
}
