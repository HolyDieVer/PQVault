package org.pqvault.app

import android.app.Application
import android.net.Uri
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
    val pqcKeyReady: Boolean = false,
    val pqcKeysPendingVerification: Boolean = false,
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
    private val biometricFactory: (File) -> BiometricUnlock? = { null },
    private val biometricAvailability: (Application) -> Boolean = { false },
    private val pqcNative: PqcVaultNative = jniPqcVaultNative,
) : AndroidViewModel(application) {
    private val documents = AndroidDocumentIo(application)
    private val files = VaultFileStorage(documents, File(application.filesDir, "vault-recovery"))
    @Volatile private var location: VaultLocation? = null
    @Volatile private var candidate: VaultLocation? = null
    @Volatile private var newDocument = false
    private val preferences = application.getSharedPreferences("appearance", 0)
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(ioDispatcher + cleanupJob)
    private val leases = NativeSessionLease(::enqueueKeyClose)
    private val keyStorage = PqcKeyStorage(File(application.noBackupFilesDir, "pqc"))
    private class PendingPqcKeys(val encrypted: ByteArray, val fingerprints: ByteArray, val epoch: Long) {
        @Volatile var persisted = false
        fun clear() { encrypted.fill(0); fingerprints.fill(0) }
    }
    @Volatile private var pendingPqcKeys: PendingPqcKeys? = null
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
        inputRevision = leases.epoch(),
        pqcKeyReady = pendingPqcKeys?.let { it.epoch == leases.epoch() && it.persisted } == true,
        pqcKeysPendingVerification = pendingPqcKeys?.let { it.epoch == leases.epoch() } == true,
        darkTheme = when (preferences.getString("theme", "system")) {
            "dark" -> true; "light" -> false; else -> null
        },
        autoLockSeconds = AutoLockSettings.storedSeconds(runCatching {
            preferences.getInt("auto-lock-seconds", AutoLockSettings.DEFAULT_SECONDS)
        }.getOrDefault(AutoLockSettings.DEFAULT_SECONDS))
    )

    private fun enqueueKeyClose(key: Long) {
        cleanupScope.launch { runCatching { pqcNative.pqcCloseKeys(key) } }
    }

    // The v1 KEK slot cannot authorize PQC keys. Keep old callers fail-closed.
    fun attachBiometricPrompt(owner: Any, prompt: BiometricPromptAdapter) { prompt.cancel() }
    fun detachBiometricPrompt(owner: Any) = Unit
    fun openBiometricSettings() = Unit
    fun closeBiometricSettings() = Unit
    fun cancelBiometric() = Unit
    fun enrollBiometric(password: ByteArray) { password.fill(0) }
    fun unlockBiometric() = Unit
    fun disableBiometric() = Unit

    private fun clearPendingKeys() {
        pendingPqcKeys?.clear()
        pendingPqcKeys = null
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
            } catch (error: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error =
                    if (unsupportedFormat(error)) "Цей формат файлу не підтримується."
                    else "Не вдалося відкрити файл. Оберіть доступну базу PQVault (.pqv).")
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
        state.value = lockedState().copy(screen = Screen.Files, canReturnToCurrent = location != null)
    }

    fun returnToCurrent() {
        if (backgrounded || state.value.busy || location == null) return
        lock()
        candidate = null; newDocument = false
        state.value = lockedState()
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

    /** First input prepares encrypted bytes only; the password is never retained. */
    fun preparePqcKeys(password: ByteArray) {
        if (backgrounded || state.value.busy || leases.current() != 0L || !newDocument || candidate == null || pendingPqcKeys != null) {
            password.fill(0); return
        }
        val source = candidate!!
        val epoch = leases.beginPassword(password)
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var pending: PendingPqcKeys? = null
            try {
                withContext(ioDispatcher) { operation.withLock {
                    if (!requestIsCurrent(source, epoch)) return@withLock
                    // JNI wipes each input. A short-lived copy permits initial fingerprint proof.
                    val input = password.copyOf()
                    val encrypted = try { pqcNative.pqcCreateKeys(input) } finally { input.fill(0) }
                    var retained = false
                    var key = 0L
                    try {
                        if (!requestIsCurrent(source, epoch)) return@withLock
                        val returned = pqcNative.pqcUnlockKeys(encrypted, password)
                        check(leases.registerKey(returned, epoch)) { "PQC key admission failed" }
                        key = returned // Adopt before crossing any cancellable context boundary.
                        val fingerprints = pqcNative.pqcKeyFingerprints(key)
                        require(fingerprints.size == 64)
                        if (!requestIsCurrent(source, epoch)) { fingerprints.fill(0); return@withLock }
                        pending = PendingPqcKeys(encrypted, fingerprints, epoch)
                        retained = true
                    } finally {
                        if (key > 0) { leases.clearKey(key); enqueueKeyClose(key) }
                        if (!retained) encrypted.fill(0)
                    }
                } }
                if (requestIsCurrent(source, epoch) && pending != null) {
                    pendingPqcKeys = pending
                    pending = null
                    state.value = lockedState()
                }
            } catch (_: Exception) {
                if (requestIsCurrent(source, epoch)) state.value = lockedState().copy(error = "Не вдалося підготувати ключ. Спробуйте ще раз.")
            } catch (_: LinkageError) {
                if (requestIsCurrent(source, epoch)) state.value = lockedState().copy(error = "Не вдалося підготувати ключ. Спробуйте ще раз.")
            } finally { pending?.clear(); leases.finishPassword(password) }
        }
    }

    /** A fresh repeated input authenticates exact stored bytes before any vault is created. */
    fun verifyPqcKeys(password: ByteArray) {
        val pending = pendingPqcKeys
        val source = candidate
        if (backgrounded || state.value.busy || leases.current() != 0L || !newDocument || pending == null || source == null || pending.epoch != leases.epoch()) {
            password.fill(0); return
        }
        val epoch = leases.beginPassword(password)
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(ioDispatcher) { operation.withLock {
                    if (!requestIsCurrent(source, epoch)) return@withLock null
                    var key = 0L
                    try {
                        val encrypted = if (pending.persisted) keyStorage.read(pending.fingerprints) else pending.encrypted
                        try {
                            val returned = pqcNative.pqcUnlockKeys(encrypted, password)
                            check(leases.registerKey(returned, epoch)) { "PQC key admission failed" }
                            key = returned
                            val fingerprints = pqcNative.pqcKeyFingerprints(key)
                            try {
                                require(fingerprints.size == 64 && fingerprints.contentEquals(pending.fingerprints))
                                check(requestIsCurrent(source, epoch))
                                if (!pending.persisted) {
                                    keyStorage.createVerified(fingerprints, encrypted) { readBack ->
                                        // Source bytes were freshly authenticated above. Storage checks exact
                                        // staged/final equality; public fingerprints and epoch are also required.
                                        requestIsCurrent(source, epoch) && readBack.contentEquals(encrypted) &&
                                            fingerprints.contentEquals(pending.fingerprints)
                                    }
                                    pending.persisted = true
                                }
                                check(requestIsCurrent(source, epoch))
                                opened = try { consumeKey(key) { pqcNative.create(key) } }
                                finally { key = 0L }
                                check(leases.register(opened, epoch)) { "PQC vault admission failed" }
                                persist(opened, source, epoch, create = true)
                                readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true,
                                    pqcKeyReady = true, pqcKeysPendingVerification = false))
                            } finally { fingerprints.fill(0) }
                        } finally { if (encrypted !== pending.encrypted) encrypted.fill(0) }
                    } finally { if (key > 0) { leases.clearKey(key); enqueueKeyClose(key) } }
                } }
                if (next != null && sessionIsCurrent(opened, epoch) && !backgrounded) {
                    location = source; candidate = null; newDocument = false
                    clearPendingKeys()
                    state.value = next.copy(canReturnToCurrent = false, notice = null)
                    opened = 0L
                } else discardOpenedNative(opened)
            } catch (_: Exception) {
                discardOpenedNative(opened)
                if (leases.epoch() == epoch && !backgrounded) state.value = lockedState().copy(error = "Не вдалося створити базу. Перевірте пароль і доступ до файлу.")
            } catch (_: LinkageError) {
                discardOpenedNative(opened)
                if (leases.epoch() == epoch && !backgrounded) state.value = lockedState().copy(error = "Не вдалося створити базу. Перевірте пароль і доступ до файлу.")
            } finally { leases.finishPassword(password) }
        }
    }

    /** Positive successful returns consume the key; failures still need best-effort cleanup. */
    private fun consumeKey(key: Long, action: () -> Long): Long {
        try { return action().also { check(it > 0L) { "Invalid PQC vault handle" } } }
        catch (error: Exception) { enqueueKeyClose(key); throw error }
        catch (error: LinkageError) { enqueueKeyClose(key); throw error }
        finally { leases.clearKey(key) }
    }

    private fun unsupportedFormat(error: Exception) = error.message in setOf(
        "Not a PQVault file", "Unsupported PQVault format", "Unsupported PQVault envelope", "Invalid PQVault framing",
    )

    private fun requestIsCurrent(source: VaultLocation, epoch: Long) =
        !backgrounded && leases.epoch() == epoch && (candidate ?: location) === source

    /** File hashes select an untrusted local package; only native authentication admits a session. */
    fun unlock(password: ByteArray) {
        if (backgrounded || state.value.busy || leases.current() != 0L || newDocument) { password.fill(0); return }
        val source = candidate ?: location ?: run { password.fill(0); return }
        val epoch = leases.beginPassword(password)
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(ioDispatcher) { operation.withLock {
                    if (!requestIsCurrent(source, epoch)) return@withLock null
                    val encrypted = files.open(source) // Bounded v2 framing precedes hash lookup.
                    try {
                        check(requestIsCurrent(source, epoch))
                        val expected = encrypted.copyOfRange(80, 144)
                        val packageBytes = keyStorage.read(expected)
                        var key = 0L
                        try {
                            check(requestIsCurrent(source, epoch))
                            val returned = pqcNative.pqcUnlockKeys(packageBytes, password)
                            check(leases.registerKey(returned, epoch)) { "PQC key admission failed" }
                            key = returned
                            val fingerprints = pqcNative.pqcKeyFingerprints(key)
                            try { require(fingerprints.size == 64 && fingerprints.contentEquals(expected)) }
                            finally { fingerprints.fill(0) }
                            check(requestIsCurrent(source, epoch))
                            opened = try { consumeKey(key) { pqcNative.unlock(encrypted, key) } }
                            finally { key = 0L }
                            check(leases.register(opened, epoch)) { "PQC vault admission failed" }
                            readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true,
                                pqcKeyReady = true, pqcKeysPendingVerification = false))
                        } finally {
                            if (key > 0) { leases.clearKey(key); enqueueKeyClose(key) }
                            packageBytes.fill(0); expected.fill(0)
                        }
                    } finally { encrypted.fill(0) }
                } }
                if (next != null && sessionIsCurrent(opened, epoch) && !backgrounded) {
                    location = source; candidate = null; newDocument = false
                    state.value = next.copy(canReturnToCurrent = false, notice = null)
                    opened = 0L
                } else discardOpenedNative(opened)
            } catch (error: Exception) {
                discardOpenedNative(opened)
                if (leases.epoch() == epoch && !backgrounded) state.value = lockedState().copy(error =
                    if (unsupportedFormat(error))
                        "Цей формат файлу не підтримується."
                    else "Не вдалося відкрити базу. Перевірте пароль, відповідний ключ і доступ до файлу.")
            } catch (_: LinkageError) {
                discardOpenedNative(opened)
                if (leases.epoch() == epoch && !backgrounded) state.value = lockedState().copy(error = "Не вдалося відкрити базу. Перевірте пароль, відповідний ключ і доступ до файлу.")
            } finally { leases.finishPassword(password) }
        }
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
            } catch (_: LinkageError) {
                if (leases.epoch() == epoch) {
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
        clearPendingKeys()
        closeBiometricSettings()
        autoLock.cancel()
        autoLockJob?.cancel(); autoLockJob = null
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        entryCopy.clear()
        generator.clear()
        state.value = lockedState()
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
        clearPendingKeys()
        autoLock.cancel()
        autoLockJob?.cancel(); autoLockJob = null
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        entryCopy.clear()
        generator.clear()
        state.value = lockedState()
        clipboard.setForeground(clipboardOwner, false)
        if (current > 0) cleanupScope.launch {
            runCatching { NativeBridge.close(current) }
        }
        // Finite cleanup tasks must also accept keys returned after UI cancellation.
        // This scope has no UI lifetime parent and deliberately remains available.
        super.onCleared()
    }
}
