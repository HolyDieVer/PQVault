package org.pqvault.app

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class Screen { Files, Unlock, Entries, Detail, Edit, GroupEdit, Settings }

data class EntryView(
    val id: String, val title: String, val username: String, val url: String,
    val notes: String, val category: String?, val createdAt: Long, val modifiedAt: Long,
    val iconId: String = "key",
)

data class EntryDraft(
    val title: String, val username: String, val url: String, val notes: String,
    val categoryId: String?, val iconId: String,
)

data class VaultUiState(
    val screen: Screen = Screen.Files,
    val hasVault: Boolean = false,
    val hasLegacy: Boolean = false,
    val fileName: String? = null,
    val readOnly: Boolean = false,
    val hasRecovery: Boolean = false,
    val canReturnToCurrent: Boolean = false,
    val hasBackupSnapshot: Boolean = false,
    val backupTime: Long? = null,
    val inputRevision: Long = 0L,
    val notice: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val entries: List<EntryView> = emptyList(),
    val categories: Map<String, GroupView> = emptyMap(),
    val entryFilter: EntryFilter = EntryFilter.Groups,
    val editingGroup: String? = null,
    val selected: String? = null,
    val revealed: ByteArray? = null,
    val generatorOpen: Boolean = false,
    val generatorOptions: GeneratorOptions = GeneratorOptions(),
    val generatorBusy: Boolean = false,
    val generated: ByteArray? = null,
    val generatorError: String? = null,
    val darkTheme: Boolean? = null,
    val autoLockSeconds: Int = AutoLockSettings.DEFAULT_SECONDS,
    val biometricAvailable: Boolean = false,
    val biometricEnabled: Boolean = false,
    val canBiometricUnlock: Boolean = false,
    val biometricSettingsOpen: Boolean = false,
)

class VaultViewModel @JvmOverloads constructor(
    application: Application,
    private val passwordNative: PasswordNative = JniPasswordNative,
    private val persistenceNative: VaultPersistenceNative = jniVaultPersistenceNative,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AndroidViewModel(application) {
    private val documents = AndroidDocumentIo(application)
    private val files = VaultFileStorage(documents, File(application.filesDir, "vault-recovery"))
    @Volatile private var location: VaultLocation? = null
    @Volatile private var candidate: VaultLocation? = null
    // Ciphertext only, never saved in a Bundle/preferences. Survives the deliberate lock before SAF.
    private data class BackupSnapshot(val source: VaultLocation, val encrypted: ByteArray, val capturedAt: Long)
    private var backup: BackupSnapshot? = null
    @Volatile private var newDocument = false
    private val preferences = application.getSharedPreferences("appearance", 0)
    private val leases = NativeSessionLease()
    @Volatile private var strongBiometricReady = false
    private val biometricSlots = BiometricSlotStorage(File(application.noBackupFilesDir, "biometric"))
    private val biometric: BiometricUnlock? = if (Build.VERSION.SDK_INT >= 30)
        BiometricUnlock(biometricSlots, BiometricKeystore(), JniBiometricNative) else null
    private var biometricPrompt: BiometricPromptAdapter? = null
    private var biometricPromptOwner: Any? = null
    private var biometricRequest: BiometricUnlock.Request? = null
    private val saver = VaultSessionSaver(leases, persistenceNative)
    private val revealGeneration = AtomicLong(0)
    private val entryCopy = SecretBuffer()
    private val generator = SecretBuffer()
    private var generatorRequest = 0L
    private val clipboard = AndroidPasswordClipboard.get(application)
    private val clipboardOwner = Any()
    private val lifecycleOwners = ForegroundOwners()
    @Volatile private var backgrounded = false
    private var autoLockJob: Job? = null
    private val autoLock = BackgroundAutoLock(SystemClock::elapsedRealtime, { milliseconds, action ->
        autoLockJob?.cancel()
        autoLockJob = viewModelScope.launch { delay(milliseconds); action() }
    }, ::lock)
    private val operation = Mutex()
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(ioDispatcher + cleanupJob)
    private val state = MutableStateFlow(lockedState())
    val ui = state.asStateFlow()

    private fun lockedState() = VaultUiState(
        screen = if (candidate == null && location == null) Screen.Files else Screen.Unlock,
        hasVault = (candidate ?: location) != null && !newDocument,
        hasLegacy = documents.legacyLocation() != null,
        fileName = (candidate ?: location)?.name,
        readOnly = (candidate ?: location)?.writable == false,
        hasRecovery = (candidate ?: location)?.let(files::hasRecovery) ?: false,
        canReturnToCurrent = location != null && candidate != null,
        hasBackupSnapshot = backup != null,
        backupTime = backup?.capturedAt,
        inputRevision = leases.epoch(),
        biometricAvailable = strongBiometricAvailable(),
        biometricEnabled = (candidate ?: location)?.let { biometricSlots.exists(it.id) } == true,
        canBiometricUnlock = !newDocument && strongBiometricAvailable() &&
            (candidate ?: location)?.let { biometricSlots.exists(it.id) } == true,
        darkTheme = when (preferences.getString("theme", "system")) {
            "dark" -> true; "light" -> false; else -> null
        },
        autoLockSeconds = AutoLockSettings.storedSeconds(runCatching {
            preferences.getInt("auto-lock-seconds", AutoLockSettings.DEFAULT_SECONDS)
        }.getOrDefault(AutoLockSettings.DEFAULT_SECONDS))
    )

    private fun strongBiometricAvailable() = strongBiometricReady

    private fun refreshBiometricAvailability() {
        if (Build.VERSION.SDK_INT < 30) return
        val epoch = leases.epoch()
        viewModelScope.launch {
            val available = withContext(ioDispatcher) { BiometricKeystore.available(getApplication()) }
            if (backgrounded || !lifecycleOwners.isActive()) return@launch
            if (leases.epoch() != epoch) {
                // A foreground file selection/lock can invalidate the first query.
                // Refresh its new epoch so first-use availability does not stay unknown.
                refreshBiometricAvailability()
                return@launch
            }
            strongBiometricReady = available
            state.value = state.value.copy(biometricAvailable = available,
                canBiometricUnlock = !newDocument && available && (candidate ?: location)?.let { biometricSlots.exists(it.id) } == true)
        }
    }

    fun attachBiometricPrompt(owner: Any, prompt: BiometricPromptAdapter) {
        if (biometricPromptOwner !== owner) cancelBiometric()
        biometricPromptOwner = owner; biometricPrompt = prompt
    }

    fun detachBiometricPrompt(owner: Any) {
        if (biometricPromptOwner !== owner) return
        cancelBiometric()
        biometricPrompt = null; biometricPromptOwner = null
    }

    fun openBiometricSettings() {
        if (!backgrounded && !state.value.busy && leases.current() > 0 && strongBiometricAvailable())
            state.value = state.value.copy(biometricSettingsOpen = true, error = null)
    }

    fun closeBiometricSettings() { state.value = state.value.copy(biometricSettingsOpen = false) }

    private fun invalidateBiometric(): BiometricPromptAdapter? {
        val pending = biometricRequest
        biometricRequest = null
        biometric?.cancel()
        if (pending != null) state.value = state.value.copy(busy = false, biometricSettingsOpen = false)
        return biometricPrompt
    }

    fun cancelBiometric() { invalidateBiometric()?.cancel() }

    fun enrollBiometric(password: ByteArray) = startBiometric(password)
    fun unlockBiometric() = startBiometric(null)

    private fun startBiometric(password: ByteArray?) {
        val controller = biometric
        val prompt = biometricPrompt
        val enrolling = password != null
        val current = leases.current()
        val source = if (enrolling) location else candidate ?: location
        if (controller == null || prompt == null || source == null || backgrounded || state.value.busy ||
            !strongBiometricAvailable() || newDocument || (enrolling && (current <= 0 || candidate != null)) ||
            (!enrolling && current != 0L)) { password?.fill(0); return }
        val epoch = if (password != null) leases.beginPassword(password) else leases.epoch()
        val request = try {
            controller.begin(source.id, password) {
                !backgrounded && leases.epoch() == epoch && leases.current() == current &&
                    (if (enrolling) location === source && candidate == null else (candidate ?: location) === source)
            }
        } catch (_: Exception) {
            if (password != null) leases.finishPassword(password)
            state.value = state.value.copy(error = "Біометричний доступ недоступний для цього файла. Потрібен майстер-пароль.")
            return
        }
        biometricRequest = request
        state.value = state.value.copy(busy = true, error = null, notice = null, biometricSettingsOpen = false)
        viewModelScope.launch {
            try {
                val cipher = withContext(ioDispatcher) {
                    operation.withLock {
                        check(controller.accept(request) {})
                        val data = if (enrolling) files.readForBiometricEnrollment(source) else files.open(source)
                        check(controller.accept(request) {})
                        if (enrolling) controller.prepareEnrollment(request, current, data)
                        else controller.prepareUnlock(request, data)
                    }
                }
                if (controller.accept(request) {}) {
                    prompt.authenticate(cipher, enrolling, isCurrent = { controller.accept(request) {} },
                        onResult = { returned -> completeBiometric(request, source, epoch, enrolling, returned) },
                        onError = { biometricFailed(request, epoch) })
                } else finishBiometric(request)
            } catch (_: Exception) { biometricFailed(request, epoch) }
            finally { if (password != null) leases.finishPassword(password) }
        }
    }

    private fun completeBiometric(request: BiometricUnlock.Request, source: VaultLocation, epoch: Long,
        enrolling: Boolean, returned: javax.crypto.Cipher?) {
        val controller = biometric ?: return
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(ioDispatcher) {
                    operation.withLock {
                        check(controller.accept(request) {})
                        if (enrolling) { controller.completeEnrollment(request, returned); null }
                        else {
                            opened = controller.completeUnlock(request, returned)
                            check(controller.accept(request) {})
                            readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true,
                                biometricEnabled = true, biometricAvailable = true))
                        }
                    }
                }
                if (!controller.accept(request) {
                    if (enrolling) state.value = state.value.copy(busy = false, biometricEnabled = true,
                        notice = "Біометрію налаштовано. Майстер-пароль потрібен для відновлення та нових відбитків.")
                    else {
                        check(next != null && leases.register(opened, epoch))
                        location = source; candidate = null; newDocument = false
                        clearBackup()
                        state.value = next.copy(canReturnToCurrent = false, hasBackupSnapshot = false,
                            backupTime = null, notice = null, canBiometricUnlock = true)
                        opened = 0L // Ownership transferred to the session lease after native and snapshot checks.
                    }
                }) discardOpenedNative(opened)
            } catch (_: Exception) {
                discardOpenedNative(opened)
                biometricFailed(request, epoch)
            } finally { finishBiometric(request) }
        }
    }

    private fun biometricFailed(request: BiometricUnlock.Request, epoch: Long) {
        if (biometricRequest === request && leases.epoch() == epoch && !backgrounded)
            state.value = state.value.copy(busy = false, error = "Біометрію не підтверджено. Потрібен майстер-пароль; повторне налаштування доступне в налаштуваннях.")
        finishBiometric(request)
    }

    private fun finishBiometric(request: BiometricUnlock.Request) {
        biometric?.finish(request)
        if (biometricRequest === request) {
            biometricRequest = null
            biometricPrompt?.cancel()
        }
    }

    fun disableBiometric() {
        val source = location ?: return
        val controller = biometric ?: return
        if (backgrounded || state.value.busy || leases.current() <= 0) return
        val current = leases.current(); val epoch = leases.epoch()
        state.value = state.value.copy(busy = true, biometricSettingsOpen = false)
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { operation.withLock {
                    if (!backgrounded && sessionIsCurrent(current, epoch) && location === source) controller.disable(source.id)
                } }
                if (!backgrounded && sessionIsCurrent(current, epoch)) state.value = state.value.copy(busy = false, biometricEnabled = false,
                    notice = "Біометричний доступ вимкнено. Файл бази збережено.")
            } catch (_: Exception) {
                if (sessionIsCurrent(current, epoch)) state.value = state.value.copy(busy = false, error = "Не вдалося вимкнути біометричний доступ.")
            }
        }
    }

    fun selectDocument(uri: Uri, create: Boolean) {
        if (backgrounded) return
        if (state.value.busy) return
        lock()
        val epoch = leases.epoch()
        state.value = state.value.copy(busy = true)
        viewModelScope.launch {
            try {
                val selected = withContext(ioDispatcher) {
                    operation.withLock { readSelectedDocument(uri, create, epoch) }
                }
                if (selected != null && leases.epoch() == epoch) {
                    candidate = selected; newDocument = create; state.value = lockedState()
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося відкрити файл. Оберіть доступну базу PQVault (.pqv).")
            }
        }
    }

    private fun readSelectedDocument(uri: Uri, create: Boolean, epoch: Long): VaultLocation? {
        if (leases.epoch() != epoch) return null
        val target = documents.location(uri)
        if (!create) {
            try { files.open(target) }
            catch (error: Exception) { if (!files.hasRecovery(target)) throw error }
        }
        return target
    }

    fun selectLegacy() {
        if (backgrounded || state.value.busy) return
        lock()
        candidate = documents.legacyLocation()
        newDocument = false
        state.value = lockedState()
    }

    fun returnToFiles() {
        lock()
        candidate = null; newDocument = false
        clearBackup()
        state.value = lockedState().copy(screen = Screen.Files, canReturnToCurrent = location != null)
    }

    fun returnToCurrent() {
        if (backgrounded || state.value.busy || location == null) return
        lock()
        candidate = null; newDocument = false
        state.value = lockedState()
    }

    private fun clearBackup() {
        // Ciphertext may still be owned by an in-flight provider write; do not mutate it.
        backup = null
    }

    /** Capture committed model state before opening SAF; editor input is deliberately excluded. */
    fun prepareBackup(onReady: () -> Unit) {
        if (backgrounded || state.value.busy) return
        val source = location ?: return
        val current = leases.current()
        if (current <= 0L || candidate != null || newDocument) return
        val epoch = leases.epoch()
        val capturedAt = System.currentTimeMillis()
        clearBackup()
        hideSecret(); entryCopy.clear(); closeGenerator()
        state.value = state.value.copy(busy = true, error = null, notice = null, hasBackupSnapshot = false, backupTime = null)
        viewModelScope.launch {
            var encrypted: ByteArray? = null
            try {
                withContext(ioDispatcher) {
                    operation.withLock {
                        encrypted = saver.snapshot(current, epoch)
                    }
                }
                val snapshot = encrypted ?: return@launch
                if (!sessionIsCurrent(current, epoch)) return@launch
                // This is an intentional export of ciphertext while locked, independent of native leases.
                lock()
                backup = BackupSnapshot(source, snapshot, capturedAt)
                encrypted = null
                state.value = lockedState().copy(notice = "Копію зафіксовано до вибору місця. Вона містить збережені записи; незбережене введення редактора не включено.")
                onReady()
            } catch (_: Exception) {
                if (leases.epoch() == epoch) {
                    lock()
                    state.value = state.value.copy(error = "Не вдалося підготувати копію. Відкрийте базу й спробуйте ще раз; вихідний файл не змінено.")
                }
            } finally { encrypted?.fill(0) }
        }
    }

    fun cancelBackup() {
        if (state.value.busy) return
        clearBackup()
        state.value = state.value.copy(hasBackupSnapshot = false, backupTime = null, notice = "Експорт скасовано; вихідний файл не змінено.")
    }

    fun exportBackup(uri: Uri) {
        if (backgrounded || state.value.busy) return
        val captured = backup ?: run {
            state.value = state.value.copy(error = "Снімок недоступний. Відкрийте базу й створіть копію знову.")
            return
        }
        val epoch = leases.epoch()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    operation.withLock { exportCapturedBackup(uri, captured, epoch) }
                }
                if (leases.epoch() == epoch) {
                    clearBackup()
                    state.value = lockedState().copy(notice = "Зашифровану копію записано й перевірено читанням. Для відновлення потрібні цей файл і майстер-пароль.")
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Копію не підтверджено. Оберіть новий порожній файл і повторіть експорт; вихідну базу не змінено.")
            }
        }
    }

    private fun exportCapturedBackup(uri: Uri, captured: BackupSnapshot, epoch: Long) {
        if (leases.epoch() != epoch) return
        val target = documents.location(uri)
        if (leases.epoch() != epoch) return
        files.exportBackup(captured.source, target, captured.encrypted) { leases.epoch() == epoch }
    }

    fun exportRecovery(uri: Uri) {
        if (backgrounded) return
        val source = candidate ?: location ?: return
        if (!files.hasRecovery(source)) return
        lock()
        val epoch = leases.epoch()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val destination = withContext(ioDispatcher) {
                    operation.withLock {
                        val target = documents.location(uri)
                        if (leases.epoch() != epoch) return@withLock null
                        files.exportRecovery(source, target) { leases.epoch() == epoch }
                        target
                    }
                }
                if (destination != null && leases.epoch() == epoch) {
                    candidate = destination; newDocument = false; state.value = lockedState().copy(notice = "Відкрийте копію майстер-паролем для перевірки. Попередню базу не замінено.")
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося зберегти копію. Оберіть інше місце; зашифроване відновлення збережено.")
            }
        }
    }

    fun unlock(password: ByteArray) {
        if (backgrounded || state.value.busy || leases.current() != 0L) { password.fill(0); return }
        val source = candidate ?: location ?: run { password.fill(0); return }
        val creating = newDocument
        val epoch = leases.beginPassword(password)
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(ioDispatcher) {
                    operation.withLock {
                        openSnapshot(source, creating, password, epoch) { opened = it }
                    }
                }
                if (next != null && leases.epoch() == epoch) {
                    location = source; candidate = null; newDocument = false
                    clearBackup()
                    state.value = next.copy(canReturnToCurrent = false, hasBackupSnapshot = false, backupTime = null, notice = null)
                } else discardOpenedNative(opened)
            } catch (_: Exception) {
                discardOpenedNative(opened)
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося відкрити базу. Перевірте пароль і доступ до файлу.")
            } finally { leases.finishPassword(password) }
        }
    }

    private fun openSnapshot(source: VaultLocation, creating: Boolean, password: ByteArray, epoch: Long, onOpened: (Long) -> Unit): VaultUiState? {
        if (leases.epoch() != epoch) return null
        val encrypted = if (!creating) files.open(source) else null
        if (leases.epoch() != epoch) return null
        val opened = if (encrypted != null) NativeBridge.unlock(encrypted, password) else NativeBridge.create(password)
        // The caller owns cleanup before any registration, persistence or snapshot can fail.
        onOpened(opened)
        if (!leases.register(opened, epoch)) {
            discardNative(opened); onOpened(0L); return null
        }
        if (creating) persist(opened, source, epoch, create = true)
        return readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true, busy = false))
    }

    private suspend fun discardOpenedNative(opened: Long) {
        if (opened != 0L) withContext(NonCancellable + ioDispatcher) { discardNative(opened) }
    }

    private fun discardNative(native: Long) {
        leases.clear(native)
        runCatching { NativeBridge.close(native) }
    }

    private fun persist(current: Long, source: VaultLocation, epoch: Long, create: Boolean = false) {
        saver.persist(current, epoch, files, source, create)
    }

    private fun sessionIsCurrent(current: Long, epoch: Long) = leases.epoch() == epoch && leases.current() == current

    private fun readSnapshot(current: Long, base: VaultUiState): VaultUiState {
        val json = JSONObject(NativeBridge.snapshot(current))
        val groups = json.getJSONArray("categories")
        val categories = (0 until groups.length()).associate { index ->
            val group = groups.getJSONObject(index)
            val id = group.getString("id")
            id to GroupView(id, group.getString("name"), group.optString("icon_id", "folder"))
        }
        val rows = json.getJSONArray("entries")
        val entries = (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            EntryView(row.getString("id"), row.getString("title"), row.getString("username"),
                row.getString("url"), row.getString("notes"),
                if (row.isNull("category")) null else row.getString("category"),
                row.getLong("created_at"), row.getLong("modified_at"), row.optString("icon_id", "key"))
        }
        return base.copy(entries = entries, categories = categories, busy = false, error = null)
    }

    private fun mutate(cleanup: () -> Unit = {}, action: (Long) -> Unit) {
        if (backgrounded) { cleanup(); return }
        if (state.value.busy) { cleanup(); return }
        val current = leases.current()
        if (current <= 0) { cleanup(); return }
        val source = location?.takeIf { it.writable } ?: run { cleanup(); return }
        var pendingAction: ((Long) -> Unit)? = action
        val epoch = leases.epoch()
        hideSecret()
        entryCopy.clear()
        closeGenerator()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val next = withContext(ioDispatcher) {
                    operation.withLock {
                        if (!sessionIsCurrent(current, epoch)) return@withLock null
                        pendingAction?.invoke(current)
                        pendingAction = null
                        persist(current, source, epoch)
                        readSnapshot(current, state.value.copy(screen = Screen.Entries, selected = null))
                    }
                }
                if (leases.epoch() == epoch && next != null) state.value = next
            } catch (_: Exception) {
                if (leases.epoch() == epoch) {
                    // Close the native session; provider failures may require encrypted recovery.
                    lock()
                    state.value = state.value.copy(error = "Не вдалося зберегти файл. Якщо доступна копія відновлення, збережіть її в інше місце.")
                }
            } finally { pendingAction = null; cleanup() }
        }
    }

    fun saveEntry(existing: EntryView?, draft: EntryDraft, password: ByteArray) {
        if (backgrounded) { password.fill(0); return }
        if (draft.title.isBlank() || (existing == null && password.isEmpty())) {
            password.fill(0)
            state.value = state.value.copy(error = "Вкажіть назву й пароль.")
            return
        }
        if (state.value.busy || leases.current() <= 0) { password.fill(0); return }
        leases.beginPassword(password)
        mutate(cleanup = { leases.finishPassword(password) }) { current ->
            var actual = password
            try {
                if (password.isEmpty() && existing != null) actual = NativeBridge.reveal(current, existing.id)
                val category = draft.categoryId ?: JSONObject.NULL
                val now = System.currentTimeMillis() / 1000
                val entry = JSONObject().put("id", existing?.id ?: UUID.randomUUID().toString())
                    .put("title", draft.title.trim()).put("username", draft.username)
                    .put("password", actual.toString(Charsets.UTF_8)).put("url", draft.url).put("notes", draft.notes)
                    .put("category", category).put("icon_id", draft.iconId).put("created_at", existing?.createdAt ?: now).put("modified_at", now)
                NativeBridge.upsert(current, entry.toString())
            } finally { actual.fill(0); password.fill(0) }
        }
    }

    fun deleteEntry(id: String) = mutate { NativeBridge.remove(it, id) }

    fun saveGroup(id: String?, name: String, iconId: String) {
        if (backgrounded || leases.current() <= 0 || state.value.busy || state.value.readOnly || state.value.screen != Screen.GroupEdit) return
        if (name.isBlank() || name.trim().toByteArray(Charsets.UTF_8).size > 512) {
            state.value = state.value.copy(error = "Вкажіть назву групи до 512 байтів.")
            return
        }
        val json = JSONObject().put("id", id ?: UUID.randomUUID().toString())
            .put("name", name.trim()).put("icon_id", iconId).toString()
        mutate { NativeBridge.upsertCategory(it, json) }
    }

    fun openEntries(filter: EntryFilter) {
        if (backgrounded || leases.current() <= 0 || state.value.busy) return
        if (filter is EntryFilter.Group && filter.id !in state.value.categories) return
        navigate(Screen.Entries)
        state.value = state.value.copy(entryFilter = filter, editingGroup = null)
    }

    fun editGroup(id: String? = null) {
        if (backgrounded || leases.current() <= 0 || state.value.busy || state.value.readOnly || (id != null && id !in state.value.categories)) return
        navigate(Screen.GroupEdit)
        if (state.value.screen == Screen.GroupEdit) state.value = state.value.copy(editingGroup = id)
    }

    fun navigate(screen: Screen, selected: String? = null) {
        if (backgrounded || leases.current() <= 0 || state.value.busy) return
        if ((screen == Screen.Edit || screen == Screen.GroupEdit) && state.value.readOnly) return
        hideSecret()
        entryCopy.clear()
        closeGenerator()
        state.value = state.value.copy(screen = screen, selected = selected, error = null)
    }

    fun setForeground(active: Boolean) = clipboard.setForeground(clipboardOwner, active)
    fun onClipboardFocus() = clipboard.retryExpired()

    /** Enforce the deadline before composing or granting clipboard access. */
    fun onForeground(owner: Any) {
        autoLock.foreground()
        autoLockJob?.cancel(); autoLockJob = null
        lifecycleOwners.set(owner, true)
        backgrounded = false
        setForeground(true)
        refreshBiometricAvailability()
    }

    fun onBackground(owner: Any, immediately: Boolean = false) {
        lifecycleOwners.set(owner, false)
        if (lifecycleOwners.isActive()) return
        if (backgrounded && !immediately) return
        backgrounded = true
        closeBiometricSettings()
        setForeground(false)
        // In-flight unlock/save cannot retain a session safely across a provider boundary.
        if (immediately || leases.current() <= 0 || state.value.busy) { lock(); return }
        hideSecret()
        entryCopy.clear()
        closeGenerator()
        leases.invalidatePending()
        if (state.value.screen == Screen.Edit || state.value.screen == Screen.GroupEdit) {
            state.value = state.value.copy(screen = Screen.Entries, selected = null, editingGroup = null)
        }
        autoLock.background(state.value.autoLockSeconds)
    }

    fun setAutoLockSeconds(seconds: Int) {
        if (backgrounded || seconds !in 0..AutoLockSettings.MAX_SECONDS) return
        preferences.edit { putInt("auto-lock-seconds", seconds) }
        state.value = state.value.copy(autoLockSeconds = seconds)
    }

    private fun copyPasswordBytes(bytes: ByteArray) {
        if (clipboard.copy(bytes)) {
            Toast.makeText(getApplication(), "Пароль скопійовано", Toast.LENGTH_SHORT).show()
        } else {
            val error = "Не вдалося скопіювати пароль. Поверніться до застосунку й спробуйте ще раз."
            state.value = if (state.value.generatorOpen) state.value.copy(generatorError = error)
                else state.value.copy(error = error)
        }
    }

    fun copyEntryPassword(id: String) {
        if (backgrounded) return
        val current = leases.current()
        if (current <= 0 || state.value.busy || state.value.screen != Screen.Detail || state.value.selected != id) return
        val epoch = leases.epoch()
        val request = entryCopy.begin()
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    operation.withLock { readEntryPassword(current, id, epoch, request) }
                }
                // Runs on Main without suspension between validation and clipboard write.
                if (sessionIsCurrent(current, epoch) && state.value.screen == Screen.Detail && state.value.selected == id) {
                    entryCopy.consume(request) { copyPasswordBytes(it.copyOf()) }
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch && entryCopy.isCurrent(request)) {
                    state.value = state.value.copy(error = "Не вдалося скопіювати пароль.")
                }
            } finally { entryCopy.discard(request) }
        }
    }

    private fun readEntryPassword(current: Long, id: String, epoch: Long, request: Long) {
        if (leases.epoch() == epoch && entryCopy.isCurrent(request)) {
            entryCopy.complete(request, passwordNative.reveal(current, id))
        }
    }

    fun openGenerator() {
        if (backgrounded) return
        if (leases.current() <= 0 || state.value.busy || state.value.readOnly || state.value.screen != Screen.Edit) return
        closeGenerator()
        state.value = state.value.copy(generatorOpen = true)
    }

    fun closeGenerator() {
        generator.clear()
        state.value = state.value.copy(generatorOpen = false, generatorBusy = false, generated = null, generatorError = null)
    }

    fun setGeneratorOptions(options: GeneratorOptions) {
        if (backgrounded) return
        if (!state.value.generatorOpen) return
        generator.clear()
        state.value = state.value.copy(generatorOptions = options, generated = null, generatorBusy = false, generatorError = null)
    }

    fun generatePassword() {
        if (backgrounded) return
        if (leases.current() <= 0 || !state.value.generatorOpen || state.value.generatorBusy) return
        val options = state.value.generatorOptions
        val error = options.validationError()
        if (error != null) { state.value = state.value.copy(generatorError = error); return }
        val epoch = leases.epoch()
        val request = generator.begin()
        generatorRequest = request
        state.value = state.value.copy(generatorBusy = true, generated = null, generatorError = null)
        viewModelScope.launch {
            var retained = false
            try {
                withContext(ioDispatcher) { generatePasswordBytes(options, epoch, request) }
                if (leases.epoch() == epoch && state.value.generatorOpen) {
                    retained = generator.read(request) { bytes ->
                        state.value = state.value.copy(generated = bytes, generatorBusy = false)
                    }
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch && generator.isCurrent(request) && state.value.generatorOpen) {
                    state.value = state.value.copy(generatorBusy = false, generatorError = "Не вдалося згенерувати пароль. Спробуйте ще раз.")
                }
            } finally { if (!retained) generator.discard(request) }
        }
    }

    private fun generatePasswordBytes(options: GeneratorOptions, epoch: Long, request: Long) {
        if (leases.epoch() == epoch && generator.isCurrent(request)) {
            generator.complete(request, passwordNative.generate(options.length, options.types))
        }
    }

    fun copyGeneratedPassword() {
        if (backgrounded) return
        if (leases.current() <= 0 || !state.value.generatorOpen || state.value.generatorBusy) return
        generator.read(generatorRequest) { copyPasswordBytes(it.copyOf()) }
    }

    fun useGeneratedPassword(onUse: (ByteArray) -> Unit) {
        if (backgrounded) return
        if (leases.current() <= 0 || !state.value.generatorOpen || state.value.generatorBusy) return
        if (generator.consume(generatorRequest, onUse)) closeGenerator()
    }

    fun reveal(id: String) {
        if (backgrounded) return
        hideSecret()
        val current = leases.current()
        val epoch = leases.epoch()
        val request = revealGeneration.get()
        viewModelScope.launch {
            var secret: ByteArray? = null
            try {
                withContext(ioDispatcher) {
                    operation.withLock {
                        if (leases.epoch() == epoch && revealGeneration.get() == request) {
                            // Own the buffer before crossing a cancellable context boundary.
                            secret = NativeBridge.reveal(current, id)
                        }
                    }
                }
                if (secret != null && leases.epoch() == epoch && revealGeneration.get() == request && state.value.screen == Screen.Detail && state.value.selected == id) {
                    state.value = state.value.copy(revealed = secret)
                    secret = null
                }
            } catch (_: Exception) { /* The current screen already hides unavailable secrets. */ }
            finally { secret?.fill(0) }
        }
    }

    fun hideSecret() {
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        state.value = state.value.copy(revealed = null)
    }

    fun setTheme(dark: Boolean?) {
        if (backgrounded) return
        preferences.edit { putString("theme", when (dark) { true -> "dark"; false -> "light"; null -> "system" }) }
        state.value = state.value.copy(darkTheme = dark)
    }

    fun lock() {
        val current = leases.lock()
        val prompt = invalidateBiometric()
        closeBiometricSettings()
        autoLock.cancel()
        autoLockJob?.cancel(); autoLockJob = null
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        entryCopy.clear()
        generator.clear()
        state.value = lockedState()
        prompt?.cancel()
        if (current > 0) cleanupScope.launch {
            runCatching { NativeBridge.close(current) }
        }
    }

    fun refreshLockedState() {
        if (leases.current() <= 0 && !state.value.busy) state.value = lockedState().copy(
            screen = state.value.screen, error = state.value.error, notice = state.value.notice,
            canReturnToCurrent = state.value.canReturnToCurrent,
        )
    }

    override fun onCleared() {
        backgrounded = true
        val current = leases.lock()
        val prompt = invalidateBiometric()
        biometricPrompt = null; biometricPromptOwner = null
        clearBackup()
        autoLock.cancel()
        autoLockJob?.cancel(); autoLockJob = null
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        entryCopy.clear()
        generator.clear()
        state.value = lockedState()
        prompt?.cancel()
        clipboard.setForeground(clipboardOwner, false)
        if (current > 0) cleanupScope.launch {
            runCatching { NativeBridge.close(current) }
        }
        cleanupJob.complete()
        super.onCleared()
    }
}
