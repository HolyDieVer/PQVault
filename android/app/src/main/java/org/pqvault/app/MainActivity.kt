package org.pqvault.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

private const val VAULT_MIME_TYPE = "application/octet-stream"
private const val PROTOTYPE_NOTICE = "Прототип. Лише тестові дані."

class MainActivity : ComponentActivity() {
    private val vault: VaultViewModel by viewModels()
    private val foregroundOwner = Any()
    private lateinit var content: ComposeView
    private var foreground = false
    private var pendingResult: (() -> Unit)? = null
    // Android may deliver a result inside super.onStart, before the VM's foreground gate opens.
    private fun documentResult(action: () -> Unit) {
        if (foreground) action() else pendingResult = action
    }
    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument(VAULT_MIME_TYPE)) { uri ->
        documentResult { uri?.let { vault.selectDocument(it, create = true) } }
    }
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        documentResult { uri?.let { vault.selectDocument(it, create = false) } }
    }
    private val recoveryDocument = registerForActivityResult(ActivityResultContracts.CreateDocument(VAULT_MIME_TYPE)) { uri ->
        documentResult { uri?.let { vault.exportRecovery(it) } }
    }
    private val backupDocument = registerForActivityResult(ActivityResultContracts.CreateDocument(VAULT_MIME_TYPE)) { uri ->
        documentResult { if (uri != null) vault.exportBackup(uri) else vault.cancelBackup() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        content = ComposeView(this)
        setContentView(content)
    }

    override fun onStart() {
        super.onStart()
        vault.onForeground(foregroundOwner)
        if (android.os.Build.VERSION.SDK_INT >= 30)
            vault.attachBiometricPrompt(foregroundOwner, BiometricPromptController(this))
        foreground = true
        pendingResult?.let { pendingResult = null; it() }
        vault.refreshLockedState()
        content.setContent {
            val state by vault.ui.collectAsStateWithLifecycle()
            val dark = state.darkTheme ?: isSystemInDarkTheme()
            MaterialTheme(colorScheme = animatedVaultColorScheme(dark)) {
                Surface(Modifier.fillMaxSize()) {
                    VaultApp(state, vault,
                        onCreate = { vault.returnToFiles(); createDocument.launch("PQVault.pqv") },
                        onOpen = { vault.lock(); openDocument.launch(arrayOf("*/*")) },
                        onRecovery = { recoveryDocument.launch("PQVault-recovered.pqv") },
                        onBackup = { vault.prepareBackup { backupDocument.launch("PQVault-backup.pqv") } },
                        onRetryBackup = { backupDocument.launch("PQVault-backup.pqv") })
                }
            }
        }
    }

    // Dispose secret UI immediately; the ViewModel enforces the background grace deadline.
    override fun onStop() {
        foreground = false
        content.disposeComposition()
        vault.onBackground(foregroundOwner, immediately = isFinishing)
        vault.detachBiometricPrompt(foregroundOwner)
        super.onStop()
    }

    override fun onDestroy() {
        vault.detachBiometricPrompt(foregroundOwner)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) vault.onClipboardFocus()
    }
}

@Composable
internal fun VaultApp(state: VaultUiState, vault: VaultViewModel, onCreate: () -> Unit, onOpen: () -> Unit, onRecovery: () -> Unit,
    onBackup: () -> Unit = {}, onRetryBackup: () -> Unit = {}) {
    BackHandler(enabled = state.screen != Screen.Files) {
        if (state.generatorOpen) vault.closeGenerator() else when (state.screen) {
            Screen.Unlock -> vault.returnToFiles()
            Screen.Entries -> if (state.entryFilter != EntryFilter.Groups) vault.openEntries(EntryFilter.Groups) else vault.lock()
            else -> vault.navigate(Screen.Entries)
        }
    }
    if (state.screen == Screen.Files) { FilesScreen(state, vault, onCreate, onOpen); return }
    if (state.screen == Screen.Unlock) {
        key(state.inputRevision) { UnlockScreen(state, vault, onRecovery, onRetryBackup) }
        return
    }
    val selected = state.entries.find { it.id == state.selected }
    val showBack = state.screen != Screen.Entries || state.entryFilter != EntryFilter.Groups
    Scaffold(
        modifier = Modifier.safeDrawingPadding(),
        bottomBar = {
            if (state.screen == Screen.Entries) Box(Modifier.fillMaxWidth().imePadding(), contentAlignment = Alignment.Center) {
                EntryActions(state, vault)
            }
        },
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(showBack, enter = fadeIn(tween(160)) + expandHorizontally(tween(220)),
                        exit = fadeOut(tween(120)) + shrinkHorizontally(tween(220))) {
                        CompactIconAction(if (state.screen == Screen.Entries) "До груп" else "До списку",
                            R.drawable.pq_icon_back, enabled = !state.busy && showBack) {
                            if (state.screen == Screen.Entries) vault.openEntries(EntryFilter.Groups) else vault.navigate(Screen.Entries)
                        }
                    }
                    Text("PQVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    CompactIconAction("Налаштування", R.drawable.pq_icon_settings, enabled = !state.busy) { vault.navigate(Screen.Settings) }
                    CompactIconAction("Заблокувати базу", R.drawable.pq_icon_lock) { vault.lock() }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.readOnly) Text("Лише читання", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 16.dp)
                .enterMotion(state.screen to state.entryFilter)) {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 16.dp)) }
                state.notice?.let { Text(it, modifier = Modifier.padding(bottom = 16.dp)) }
                when (state.screen) {
                    Screen.Entries -> EntriesScreen(state, vault)
                    Screen.Detail -> selected?.let { DetailScreen(it, state, vault) }
                    Screen.Edit -> EditScreen(selected, state, vault)
                    Screen.GroupEdit -> GroupEditScreen(state, vault)
                    Screen.Settings -> SettingsScreen(state, vault, onBackup)
                    Screen.Unlock, Screen.Files -> Unit
                }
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
        Button(onClick = onCreate, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Створити базу") }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onOpen, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Відкрити файл") }
        if (state.canReturnToCurrent) TextButton(onClick = vault::returnToCurrent, enabled = !state.busy,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Повернутися до поточної бази") }
        Text("Резервну копію відкривайте через «Відкрити файл». Для відновлення на іншому пристрої потрібні незалежна копія .pqv і майстер-пароль. Копія лише на цьому телефоні не захищає від його втрати. Забутий майстер-пароль відновити неможливо.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        if (state.hasLegacy) TextButton(onClick = { vault.selectLegacy() }, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Відкрити базу попередньої версії") }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp)) }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
        Spacer(Modifier.height(24.dp))
        Text(PROTOTYPE_NOTICE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UnlockScreen(state: VaultUiState, vault: VaultViewModel, onRecovery: () -> Unit, onRetryBackup: () -> Unit) {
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
        if (state.canBiometricUnlock) OutlinedButton(onClick = {
            password = ""; confirmation = ""; vault.unlockBiometric()
        }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("biometric-unlock")) {
            Text("Розблокувати біометрією")
        }
        if (!state.hasVault) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(confirmation, { confirmation = it }, label = { Text("Повторіть пароль") },
                modifier = Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Text("Збережіть майстер-пароль. Без нього доступ відновити неможливо.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp)) }
        state.notice?.let { Text(it, modifier = Modifier.padding(top = 16.dp)) }
        state.backupTime?.let { Text("Стан копії: ${DateFormat.getDateTimeInstance().format(Date(it))}. Незбережене введення редактора не включено.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(24.dp))
        Button(onClick = { val bytes = password.toByteArray(Charsets.UTF_8); password = ""; confirmation = ""; vault.unlock(bytes) },
            enabled = canSubmit, modifier = Modifier.heightIn(min = 48.dp).animateContentSize(tween(160))) {
            Text(if (state.busy) "Відкриваємо…" else if (state.hasVault) "Розблокувати" else "Створити базу")
        }
        if (state.hasRecovery) OutlinedButton(onClick = onRecovery, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Зберегти відновлену копію") }
        if (state.hasBackupSnapshot) OutlinedButton(onClick = onRetryBackup, enabled = !state.busy,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Обрати місце для копії") }
        if (state.canReturnToCurrent) TextButton(onClick = { password = ""; confirmation = ""; vault.returnToCurrent() }, enabled = !state.busy,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Повернутися до поточної бази") }
        if (state.canReturnToCurrent) Text("Обраний файл буде поточною базою лише після успішної перевірки майстер-паролем. Попередній файл не перезаписується.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { vault.returnToFiles() }, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Обрати інший файл") }
        Spacer(Modifier.height(24.dp))
        Text(PROTOTYPE_NOTICE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun DetailScreen(entry: EntryView, state: VaultUiState, vault: VaultViewModel) {
    var confirmDelete by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(state.revealed) { if (state.revealed != null) { delay(10_000); vault.hideSecret() } }
    DisposableEffect(entry.id) { onDispose { vault.hideSecret() } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VaultIcon(entry.iconId)
            Text(entry.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        }
        DetailField("Логін", entry.username)
        Column {
            Text("Пароль", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(state.revealed?.toString(Charsets.UTF_8) ?: "••••••••••••", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                CompactIconAction(if (state.revealed == null) "Показати пароль на 10 секунд" else "Приховати пароль",
                    if (state.revealed == null) R.drawable.pq_icon_eye else R.drawable.pq_icon_eye_off,
                    enabled = !state.busy) { if (state.revealed == null) vault.reveal(entry.id) else vault.hideSecret() }
                CompactIconAction("Скопіювати пароль", R.drawable.pq_icon_copy, enabled = !state.busy) { vault.copyEntryPassword(entry.id) }
            }
        }
        DetailField("URL", entry.url)
        DetailField("Нотатки", entry.notes)
        DetailField("Група", state.categories[entry.category]?.name ?: "Без групи")
        DetailField("Створено", DateFormat.getDateTimeInstance().format(Date(entry.createdAt * 1000)))
        DetailField("Змінено", DateFormat.getDateTimeInstance().format(Date(entry.modifiedAt * 1000)))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { vault.navigate(Screen.Edit, entry.id) }, enabled = !state.busy && !state.readOnly,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Редагувати") }
            TextButton(onClick = { confirmDelete = true }, enabled = !state.busy && !state.readOnly,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Видалити") }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, modifier = Modifier.enterMotion(Unit),
        title = { Text("Видалити запис?") }, text = { Text("Запис буде видалено з цієї бази.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vault.deleteEntry(entry.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Видалити") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Скасувати") } })
}

@Composable
private fun DetailField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifEmpty { "Не вказано" }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
internal fun EditScreen(entry: EntryView?, state: VaultUiState, vault: VaultViewModel) {
    var title by remember(entry?.id) { mutableStateOf(entry?.title ?: "") }
    var username by remember(entry?.id) { mutableStateOf(entry?.username ?: "") }
    var password by remember(entry?.id) { mutableStateOf("") }
    var url by remember(entry?.id) { mutableStateOf(entry?.url ?: "") }
    var notes by remember(entry?.id) { mutableStateOf(entry?.notes ?: "") }
    var categoryId by remember(entry?.id) { mutableStateOf(entry?.category ?: if (entry == null) (state.entryFilter as? EntryFilter.Group)?.id else null) }
    var iconId by remember(entry?.id) { mutableStateOf(entry?.iconId ?: "key") }
    val editable = !state.busy && !state.readOnly
    DisposableEffect(entry?.id) { onDispose { vault.closeGenerator(); password = ""; notes = ""; username = ""; title = ""; url = ""; categoryId = null; iconId = "key" } }
    Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (entry == null) "Новий запис" else "Редагувати запис", style = MaterialTheme.typography.headlineMedium)
        IconPicker(iconId, enabled = editable) { iconId = it }
        OutlinedTextField(title, { title = it }, label = { Text("Назва") }, modifier = Modifier.fillMaxWidth(), enabled = editable)
        OutlinedTextField(username, { username = it }, label = { Text("Логін") }, modifier = Modifier.fillMaxWidth(), enabled = editable)
        OutlinedTextField(password, { password = it }, label = { Text("Пароль") }, supportingText = { if (entry != null) Text("Порожнє поле зберігає поточний пароль") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth().testTag("entry-password"), enabled = editable)
        OutlinedButton(onClick = { vault.openGenerator() }, enabled = editable,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Генератор паролів") }
        OutlinedTextField(url, { url = it }, label = { Text("URL") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(), enabled = editable)
        OutlinedTextField(notes, { notes = it }, label = { Text("Нотатки") }, minLines = 3, modifier = Modifier.fillMaxWidth(), enabled = editable)
        GroupSelector(categoryId, state.categories, enabled = editable) { categoryId = it }
        Button(onClick = { val bytes = password.toByteArray(Charsets.UTF_8); password = ""; vault.saveEntry(entry, EntryDraft(title, username, url, notes, categoryId, iconId), bytes) },
            modifier = Modifier.heightIn(min = 48.dp), enabled = editable && title.isNotBlank() && (entry != null || password.isNotEmpty())) { Text("Зберегти") }
    }
    if (state.generatorOpen) PasswordGeneratorDialog(state, vault) { bytes -> password = bytes.toString(Charsets.UTF_8) }
}

@Composable
private fun SettingsScreen(state: VaultUiState, vault: VaultViewModel, onBackup: () -> Unit) {
    var timeout by remember(state.autoLockSeconds) { mutableStateOf(state.autoLockSeconds.toString()) }
    val seconds = AutoLockSettings.parseSeconds(timeout)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Налаштування", style = MaterialTheme.typography.headlineLarge)
        BiometricSettings(state, vault)
        Text("Оформлення", style = MaterialTheme.typography.titleMedium)
        for ((label, value) in listOf("Як у системі" to null, "Світла тема" to false, "Темна тема" to true)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = state.darkTheme == value, onClick = { vault.setTheme(value) })
                TextButton(onClick = { vault.setTheme(value) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(label) }
            }
        }
        HorizontalDivider()
        Text("Блокування", style = MaterialTheme.typography.titleMedium)
        Text("Автоблокування після переходу у фон", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(timeout, { timeout = it.take(3) }, label = { Text("Секунд") }, singleLine = true,
            modifier = Modifier.widthIn(max = 144.dp).testTag("auto-lock-seconds"),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = seconds == null)
        Text("Від 0 до 300 секунд. 0 — блокувати одразу.", style = MaterialTheme.typography.bodySmall,
            color = if (seconds == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { seconds?.let(vault::setAutoLockSeconds) },
            enabled = seconds != null && seconds != state.autoLockSeconds, modifier = Modifier.heightIn(min = 48.dp)) { Text("Застосувати") }
        Text("Пароль приховується одразу при виході у фон або через 10 секунд на екрані. Замок блокує базу одразу.")
        Text("Дані зберігаються локально. Автоматична синхронізація й відновлення пароля відсутні.")
        HorizontalDivider()
        Text("Резервна копія", style = MaterialTheme.typography.titleMedium)
        Text("Копія містить стан бази на момент натискання: записи після «Зберегти». Незбережене введення редактора не включено. Перед вибором місця база блокується.")
        OutlinedButton(onClick = onBackup, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Зберегти зашифровану копію") }
        Text("Оберіть місце самостійно. Копія лише на цьому телефоні не захищає від його втрати. Збережіть незалежну копію .pqv та майстер-пароль; вони потрібні на іншому сумісному пристрої. Копію можна відкрити через «Відкрити файл» на стартовому екрані. Забутий майстер-пароль відновити неможливо.")
        Text(PROTOTYPE_NOTICE, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { vault.lock() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Заблокувати базу") }
    }
}
