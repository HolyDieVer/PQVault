package org.pqvault.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val vault: VaultViewModel by viewModels()
    private lateinit var content: ComposeView
    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { vault.selectDocument(it, create = true) }
    }
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vault.selectDocument(it, create = false) }
    }
    private val recoveryDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { vault.exportRecovery(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        content = ComposeView(this)
        setContentView(content)
    }

    override fun onStart() {
        super.onStart()
        vault.refreshLockedState()
        content.setContent {
            val state by vault.ui.collectAsStateWithLifecycle()
            val dark = state.darkTheme ?: isSystemInDarkTheme()
            val colors = if (dark) darkColorScheme(
                primary = Color(0xFF82DDB7), onPrimary = Color(0xFF003825),
                background = Color(0xFF101923), surface = Color(0xFF17222E),
                onBackground = Color(0xFFE8EEF4), onSurface = Color(0xFFE8EEF4),
                onSurfaceVariant = Color(0xFFB9C7D5)
            ) else lightColorScheme(
                primary = Color(0xFF006B4A), onPrimary = Color.White,
                background = Color(0xFFF6F8FA), surface = Color.White,
                onBackground = Color(0xFF182B3C), onSurface = Color(0xFF182B3C),
                onSurfaceVariant = Color(0xFF43566A)
            )
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    VaultApp(state, vault,
                        onCreate = { vault.returnToFiles(); createDocument.launch("PQVault.pqv") },
                        onOpen = { vault.returnToFiles(); openDocument.launch(arrayOf("*/*")) },
                        onRecovery = { recoveryDocument.launch("PQVault-recovered.pqv") })
                }
            }
        }
    }

    // Lock when leaving the foreground, including app switching and rotation.
    override fun onStop() { content.disposeComposition(); vault.lock(); super.onStop() }
}

@Composable
private fun VaultApp(state: VaultUiState, vault: VaultViewModel, onCreate: () -> Unit, onOpen: () -> Unit, onRecovery: () -> Unit) {
    BackHandler(enabled = state.screen != Screen.Files) {
        when (state.screen) {
            Screen.Unlock -> vault.returnToFiles()
            Screen.Entries -> vault.lock()
            else -> vault.navigate(Screen.Entries)
        }
    }
    if (state.screen == Screen.Files) { FilesScreen(state, vault, onCreate, onOpen); return }
    if (state.screen == Screen.Unlock) { UnlockScreen(state, vault, onRecovery); return }
    val selected = state.entries.find { it.id == state.selected }
    Scaffold(
        modifier = Modifier.safeDrawingPadding(),
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("PQVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vault.lock() }) { Text("Закрыть") }
                }
                if (state.screen != Screen.Entries) TextButton(onClick = { vault.navigate(Screen.Entries) }, enabled = !state.busy) { Text("К записям") }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.readOnly) Text("Лише читання", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxWidth().widthIn(max = 720.dp).padding(horizontal = 24.dp)) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 16.dp)) }
            when (state.screen) {
                Screen.Entries -> EntriesScreen(state, vault)
                Screen.Detail -> selected?.let { DetailScreen(it, state, vault) }
                Screen.Edit -> EditScreen(selected, state, vault)
                Screen.Settings -> SettingsScreen(state, vault)
                Screen.Unlock, Screen.Files -> Unit
            }
        }
    }
}

@Composable
private fun FilesScreen(state: VaultUiState, vault: VaultViewModel, onCreate: () -> Unit, onOpen: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center) {
        Text("PQVault", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
        Text("Ваші бази, ваші файли", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Text("Створіть зашифровану базу або відкрийте файл PQVault (.pqv).", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
        Button(onClick = onCreate, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Створити базу") }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onOpen, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Відкрити файл") }
        if (state.hasLegacy) TextButton(onClick = { vault.selectLegacy() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Відкрити базу попередньої версії") }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp)) }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
        Spacer(Modifier.height(24.dp))
        Text("Прототип. Лише тестові дані.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UnlockScreen(state: VaultUiState, vault: VaultViewModel, onRecovery: () -> Unit) {
    // Deliberately remember, never rememberSaveable: no secrets in saved-state bundles.
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { password = ""; confirmation = "" } }
    val canSubmit = password.isNotEmpty() && (state.hasVault || password == confirmation) && !state.busy && (state.hasVault || !state.readOnly)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("PQVault", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
        Text(if (state.hasVault) "Розблокувати базу" else "Нова база", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Text(state.fileName ?: "База.pqv", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.readOnly) Text("Лише читання", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
        OutlinedTextField(password, { password = it }, label = { Text("Майстер-пароль") },
            modifier = Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (!state.hasVault) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(confirmation, { confirmation = it }, label = { Text("Повторіть пароль") },
                modifier = Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Text("Збережіть майстер-пароль. Без нього доступ відновити неможливо.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp)) }
        Spacer(Modifier.height(24.dp))
        Button(onClick = { val bytes = password.toByteArray(Charsets.UTF_8); password = ""; confirmation = ""; vault.unlock(bytes) },
            enabled = canSubmit, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(if (state.busy) "Відкриваємо…" else if (state.hasVault) "Розблокувати" else "Створити базу")
        }
        if (state.hasRecovery) OutlinedButton(onClick = onRecovery, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Зберегти відновлену копію") }
        TextButton(onClick = { vault.returnToFiles() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Обрати інший файл") }
        Spacer(Modifier.height(24.dp))
        Text("Прототип. Лише тестові дані.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EntriesScreen(state: VaultUiState, vault: VaultViewModel) {
    var search by remember { mutableStateOf("") }
    Text("Хранилище", style = MaterialTheme.typography.headlineLarge)
    Text("${state.entries.size} записів · ${state.fileName ?: "PQVault"}", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vault.navigate(Screen.Edit) }, enabled = !state.busy && !state.readOnly) { Text("Добавить") }
        OutlinedButton(onClick = { vault.navigate(Screen.Settings) }, enabled = !state.busy) { Text("Настройки") }
    }
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(search, { search = it }, label = { Text("Поиск по названию и логину") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(16.dp))
    val entries = state.entries.filter { it.title.contains(search, true) || it.username.contains(search, true) }.sortedBy { it.title.lowercase() }
    if (entries.isEmpty()) {
        Text(if (state.entries.isEmpty()) "Добавьте первую запись" else "Ничего не найдено", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 32.dp))
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(entries, key = { it.id }) { entry ->
            Card(onClick = { vault.navigate(Screen.Detail, entry.id) }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(20.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.titleMedium)
                    if (entry.username.isNotEmpty()) Text(entry.username, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    state.categories[entry.category]?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp)) }
                }
            }
        }
    }
}

@Composable
private fun DetailScreen(entry: EntryView, state: VaultUiState, vault: VaultViewModel) {
    var confirmDelete by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(state.revealed) { if (state.revealed != null) { delay(10_000); vault.hideSecret() } }
    DisposableEffect(entry.id) { onDispose { vault.hideSecret() } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(entry.title, style = MaterialTheme.typography.headlineLarge)
        DetailField("Логин", entry.username)
        Column {
            Text("Пароль", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(state.revealed?.toString(Charsets.UTF_8) ?: "••••••••••••", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            TextButton(onClick = { if (state.revealed == null) vault.reveal(entry.id) else vault.hideSecret() }, enabled = !state.busy) {
                Text(if (state.revealed == null) "Показать на 10 секунд" else "Скрыть")
            }
        }
        DetailField("URL", entry.url)
        DetailField("Заметки", entry.notes)
        DetailField("Категория", state.categories[entry.category] ?: "Без категории")
        DetailField("Создано", DateFormat.getDateTimeInstance().format(Date(entry.createdAt * 1000)))
        DetailField("Изменено", DateFormat.getDateTimeInstance().format(Date(entry.modifiedAt * 1000)))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vault.navigate(Screen.Edit, entry.id) }, enabled = !state.busy && !state.readOnly) { Text("Изменить") }
            OutlinedButton(onClick = { confirmDelete = true }, enabled = !state.busy && !state.readOnly) { Text("Удалить") }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Удалить запись?") }, text = { Text("Запись будет удалена из этого хранилища.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vault.deleteEntry(entry.id) }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } })
}

@Composable
private fun DetailField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifEmpty { "Не указано" }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun EditScreen(entry: EntryView?, state: VaultUiState, vault: VaultViewModel) {
    var title by remember(entry?.id) { mutableStateOf(entry?.title ?: "") }
    var username by remember(entry?.id) { mutableStateOf(entry?.username ?: "") }
    var password by remember(entry?.id) { mutableStateOf("") }
    var url by remember(entry?.id) { mutableStateOf(entry?.url ?: "") }
    var notes by remember(entry?.id) { mutableStateOf(entry?.notes ?: "") }
    var category by remember(entry?.id) { mutableStateOf(state.categories[entry?.category] ?: "") }
    DisposableEffect(entry?.id) { onDispose { password = ""; notes = ""; username = ""; title = ""; url = ""; category = "" } }
    Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (entry == null) "Новая запись" else "Изменить запись", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(bottom = 12.dp))
        OutlinedTextField(title, { title = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        OutlinedTextField(username, { username = it }, label = { Text("Логин") }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        OutlinedTextField(password, { password = it }, label = { Text("Пароль") }, supportingText = { if (entry != null) Text("Пустое поле сохраняет текущий пароль") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        OutlinedTextField(url, { url = it }, label = { Text("URL") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        OutlinedTextField(notes, { notes = it }, label = { Text("Заметки") }, minLines = 3, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        OutlinedTextField(category, { category = it }, label = { Text("Категория") }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        Button(onClick = { val bytes = password.toByteArray(Charsets.UTF_8); password = ""; vault.saveEntry(entry, title, username, bytes, url, notes, category) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !state.busy && title.isNotBlank() && (entry != null || password.isNotEmpty())) { Text("Сохранить") }
    }
}

@Composable
private fun SettingsScreen(state: VaultUiState, vault: VaultViewModel) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineLarge)
        Text("Оформление", style = MaterialTheme.typography.titleMedium)
        for ((label, value) in listOf("Как в системе" to null, "Светлая тема" to false, "Тёмная тема" to true)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = state.darkTheme == value, onClick = { vault.setTheme(value) })
                TextButton(onClick = { vault.setTheme(value) }) { Text(label) }
            }
        }
        HorizontalDivider()
        Text("Блокировка", style = MaterialTheme.typography.titleMedium)
        Text("Приложение закрывает хранилище при переходе в фон. Пароль скрывается через 10 секунд.")
        Text("Данные хранятся локально. Автоматическая синхронизация и восстановление пароля отсутствуют.")
        Text("Прототип. Только тестовые данные.", color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { vault.lock() }) { Text("Закрыть хранилище") }
    }
}
