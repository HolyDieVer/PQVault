package org.pqvault.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun EntriesScreen(state: VaultUiState, vault: VaultViewModel) {
    var search by remember(state.entryFilter) { mutableStateOf("") }
    val filter = state.entryFilter
    val group = (filter as? EntryFilter.Group)?.let { state.categories[it.id] }
    val entries = remember(state.entries, filter, search) { entriesFor(state.entries, filter, search) }
    val counts = remember(state.entries) { state.entries.groupingBy { it.category }.eachCount() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CompactVaultSearch(search, { search = it },
                if (filter == EntryFilter.Groups) "Пошук груп" else "Назва або логін", Modifier.weight(1f))
            if (filter == EntryFilter.Groups) {
                TextButton(onClick = { vault.openEntries(EntryFilter.All) }, enabled = !state.busy,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Усі записи" }) {
                    VaultIcon("key"); Spacer(Modifier.width(4.dp)); Text("Записи")
                }
            }
        }
        if (group != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaultIcon(group.iconId, group = true)
            Text(group.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            CompactIconAction("Редагувати групу", R.drawable.pq_icon_edit, enabled = !state.busy && !state.readOnly) { vault.editGroup(group.id) }
        }
        if (filter == EntryFilter.Ungrouped) Text("Без групи", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("vault-list"), contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (filter == EntryFilter.Groups) {
                item(key = "ungrouped") { GroupRow("Без групи", "folder", counts[null] ?: 0, !state.busy,
                    Modifier.animateItem(fadeInSpec = tween(160), fadeOutSpec = null)) { vault.openEntries(EntryFilter.Ungrouped) } }
                val groups = state.categories.values.filter { it.name.contains(search, ignoreCase = true) }.sortedBy { it.name.lowercase() }
                items(groups, key = { "group:${it.id}" }) { row ->
                    GroupRow(row.name, row.iconId, counts[row.id] ?: 0, !state.busy,
                        Modifier.animateItem(fadeInSpec = tween(160), fadeOutSpec = null)) { vault.openEntries(EntryFilter.Group(row.id)) }
                }
                if (groups.isEmpty()) item { Text(if (search.isBlank()) "Додайте групу або відкрийте записи." else "Груп не знайдено.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp)) }
            } else {
                items(entries, key = { "entry:${it.id}" }) { entry ->
                    EntryRow(entry, if (filter == EntryFilter.All) state.categories[entry.category]?.name else null, !state.busy,
                        Modifier.animateItem(fadeInSpec = tween(160), fadeOutSpec = null)) {
                        vault.navigate(Screen.Detail, entry.id)
                    }
                }
                if (entries.isEmpty()) item { Text(if (search.isBlank()) "Тут ще немає записів." else "Записів не знайдено.",
                    modifier = Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: EntryView, groupName: String?, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Card(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(), interactionSource = interaction,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(12.dp).heightIn(min = 48.dp).pressMotion(interaction), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VaultIcon(entry.iconId)
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium)
                if (entry.username.isNotEmpty()) Text(entry.username, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                groupName?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun CompactVaultSearch(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(value, onValueChange = { onChange(it.take(512)) }, singleLine = true,
        modifier = modifier.heightIn(min = 48.dp).testTag("vault-search").semantics { contentDescription = label },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), decorationBox = { inner ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.pq_icon_search), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            }
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryActions(state: VaultUiState, vault: VaultViewModel) {
    Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
        Column {
            HorizontalDivider()
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { vault.navigate(Screen.Edit) }, enabled = !state.busy && !state.readOnly,
                    modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Icon(painterResource(R.drawable.pq_icon_plus), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp)); Text("Додати запис")
                }
                OutlinedButton(onClick = { vault.editGroup() }, enabled = !state.busy && !state.readOnly,
                    modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Icon(painterResource(R.drawable.pq_icon_folder_plus), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp)); Text("Додати групу")
                }
            }
        }
    }
}

@Composable
private fun GroupRow(name: String, iconId: String, count: Int, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Card(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(), interactionSource = interaction,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(12.dp).heightIn(min = 48.dp).pressMotion(interaction), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VaultIcon(iconId, group = true)
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text("Записів: $count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(androidx.compose.ui.res.painterResource(R.drawable.pq_icon_chevron_right), null, Modifier.size(24.dp))
        }
    }
}

@Composable
internal fun GroupEditScreen(state: VaultUiState, vault: VaultViewModel) {
    val group = state.categories[state.editingGroup]
    var name by remember(group?.id) { mutableStateOf(group?.name ?: "") }
    var iconId by remember(group?.id) { mutableStateOf(group?.iconId ?: "folder") }
    DisposableEffect(group?.id) { onDispose { name = ""; iconId = "folder" } }
    Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (group == null) "Нова група" else "Редагувати групу", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(name, { name = it }, label = { Text("Назва групи") }, modifier = Modifier.fillMaxWidth().testTag("group-name"), enabled = !state.busy && !state.readOnly)
        IconPicker(iconId, group = true, enabled = !state.busy && !state.readOnly) { iconId = it }
        Button(onClick = { vault.saveGroup(group?.id, name, iconId) }, modifier = Modifier.heightIn(min = 48.dp),
            enabled = name.isNotBlank() && !state.busy && !state.readOnly) { Text("Зберегти") }
    }
}
