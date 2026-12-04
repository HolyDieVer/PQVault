package org.pqvault.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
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

enum class Screen { Files, Unlock, Entries, Detail, Edit, Settings }

data class EntryView(
    val id: String, val title: String, val username: String, val url: String,
    val notes: String, val category: String?, val createdAt: Long, val modifiedAt: Long
)

data class VaultUiState(
    val screen: Screen = Screen.Files,
    val hasVault: Boolean = false,
    val hasLegacy: Boolean = false,
    val fileName: String? = null,
    val readOnly: Boolean = false,
    val hasRecovery: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val entries: List<EntryView> = emptyList(),
    val categories: Map<String, String> = emptyMap(),
    val selected: String? = null,
    val revealed: ByteArray? = null,
    val darkTheme: Boolean? = null,
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val documents = AndroidDocumentIo(application)
    private val files = VaultFileStorage(documents, File(application.filesDir, "vault-recovery"))
    @Volatile private var location: VaultLocation? = null
    @Volatile private var newDocument = false
    private val preferences = application.getSharedPreferences("appearance", 0)
    private val leases = NativeSessionLease()
    private val revealGeneration = AtomicLong(0)
    private val operation = Mutex()
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(Dispatchers.IO + cleanupJob)
    private val state = MutableStateFlow(lockedState())
    val ui = state.asStateFlow()

    private fun lockedState() = VaultUiState(
        screen = if (location == null) Screen.Files else Screen.Unlock,
        hasVault = location != null && !newDocument,
        hasLegacy = documents.legacyLocation() != null,
        fileName = location?.name,
        readOnly = location?.writable == false,
        hasRecovery = location?.let(files::hasRecovery) ?: false,
        darkTheme = when (preferences.getString("theme", "system")) {
            "dark" -> true; "light" -> false; else -> null
        }
    )

    fun selectDocument(uri: Uri, create: Boolean) {
        returnToFiles()
        val epoch = leases.epoch()
        state.value = state.value.copy(busy = true)
        viewModelScope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (leases.epoch() != epoch) return@withLock null
                        val target = documents.location(uri)
                        if (!create) {
                            try { files.open(target) }
                            catch (error: Exception) { if (!files.hasRecovery(target)) throw error }
                        }
                        target
                    }
                }
                if (selected != null && leases.epoch() == epoch) {
                    location = selected; newDocument = create; state.value = lockedState()
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося відкрити файл. Оберіть доступну базу PQVault (.pqv).")
            }
        }
    }

    fun selectLegacy() {
        returnToFiles()
        location = documents.legacyLocation()
        newDocument = false
        state.value = lockedState()
    }

    fun returnToFiles() {
        lock()
        location = null; newDocument = false
        state.value = lockedState()
    }

    fun exportRecovery(uri: Uri) {
        val source = location ?: return
        if (!files.hasRecovery(source)) return
        lock()
        val epoch = leases.epoch()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val destination = withContext(Dispatchers.IO) {
                    operation.withLock {
                        val target = documents.location(uri)
                        if (leases.epoch() != epoch) return@withLock null
                        files.exportRecovery(source, target)
                        target
                    }
                }
                if (destination != null && leases.epoch() == epoch) {
                    location = destination; newDocument = false; state.value = lockedState()
                }
            } catch (_: Exception) {
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося зберегти копію. Оберіть інше місце; зашифроване відновлення збережено.")
            }
        }
    }

    fun unlock(password: ByteArray) {
        if (state.value.busy) { password.fill(0); return }
        if (leases.current() != 0L) { password.fill(0); return }
        val source = location ?: run { password.fill(0); return }
        val epoch = leases.beginPassword(password)
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (leases.epoch() != epoch) return@withLock null
                        val creating = newDocument
                        val encrypted = if (!creating) files.open(source) else null
                        if (leases.epoch() != epoch) return@withLock null
                        opened = if (encrypted != null) NativeBridge.unlock(encrypted, password) else NativeBridge.create(password)
                        if (!leases.register(opened, epoch)) {
                            discardNative(opened); opened = 0; return@withLock null
                        }
                        if (creating) {
                            persist(opened, source, create = true)
                            newDocument = false
                        }
                        // Auxiliary key is reserved for later opt-in device-bound protection.
                        // Failure does not block portable master-password recovery.
                        runCatching { DeviceKey.provision() }
                        readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true, busy = false))
                    }
                }
                if (next != null && leases.epoch() == epoch) {
                    state.value = next
                } else if (opened != 0L) {
                    withContext(NonCancellable + Dispatchers.IO) { discardNative(opened) }
                }
            } catch (_: Exception) {
                if (opened != 0L) withContext(NonCancellable + Dispatchers.IO) { discardNative(opened) }
                if (leases.epoch() == epoch) state.value = lockedState().copy(error = "Не вдалося відкрити базу. Перевірте пароль і доступ до файлу.")
            } finally { leases.finishPassword(password) }
        }
    }

    private fun discardNative(native: Long) {
        leases.clear(native)
        runCatching { NativeBridge.close(native) }
    }

    private fun persist(current: Long, source: VaultLocation, create: Boolean = false) {
        val encrypted = NativeBridge.save(current)
        if (create) files.create(source, encrypted) else files.save(source, encrypted)
    }

    private fun readSnapshot(current: Long, base: VaultUiState): VaultUiState {
        val json = JSONObject(NativeBridge.snapshot(current))
        val groups = json.getJSONArray("categories")
        val categories = (0 until groups.length()).associate { index ->
            val group = groups.getJSONObject(index); group.getString("id") to group.getString("name")
        }
        val rows = json.getJSONArray("entries")
        val entries = (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            EntryView(row.getString("id"), row.getString("title"), row.getString("username"),
                row.getString("url"), row.getString("notes"),
                if (row.isNull("category")) null else row.getString("category"),
                row.getLong("created_at"), row.getLong("modified_at"))
        }
        return base.copy(entries = entries, categories = categories, busy = false, error = null)
    }

    private fun mutate(cleanup: () -> Unit = {}, action: (Long) -> Unit) {
        if (state.value.busy) { cleanup(); return }
        val current = leases.current()
        if (current <= 0) { cleanup(); return }
        val source = location
        if (source == null || !source.writable) { cleanup(); return }
        var pendingAction: ((Long) -> Unit)? = action
        val epoch = leases.epoch()
        hideSecret()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (leases.epoch() != epoch || leases.current() != current) return@withLock null
                        pendingAction?.invoke(current)
                        pendingAction = null
                        persist(current, source)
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

    fun saveEntry(existing: EntryView?, title: String, username: String, password: ByteArray, url: String, notes: String, categoryName: String) {
        if (title.isBlank() || (existing == null && password.isEmpty())) {
            password.fill(0)
            state.value = state.value.copy(error = "Укажите название и пароль.")
            return
        }
        if (state.value.busy || leases.current() <= 0) { password.fill(0); return }
        leases.beginPassword(password)
        mutate(cleanup = { leases.finishPassword(password) }) { current ->
            var actual = password
            try {
                if (password.isEmpty() && existing != null) actual = NativeBridge.reveal(current, existing.id)
                val category = if (categoryName.isBlank()) JSONObject.NULL else NativeBridge.addCategory(current, categoryName)
                val now = System.currentTimeMillis() / 1000
                val entry = JSONObject().put("id", existing?.id ?: UUID.randomUUID().toString())
                    .put("title", title.trim()).put("username", username)
                    .put("password", actual.toString(Charsets.UTF_8)).put("url", url).put("notes", notes)
                    .put("category", category).put("created_at", existing?.createdAt ?: now).put("modified_at", now)
                NativeBridge.upsert(current, entry.toString())
            } finally { actual.fill(0); password.fill(0) }
        }
    }

    fun deleteEntry(id: String) = mutate { NativeBridge.remove(it, id) }

    fun navigate(screen: Screen, selected: String? = null) {
        if (leases.current() <= 0 || state.value.busy) return
        if (screen == Screen.Edit && state.value.readOnly) return
        hideSecret()
        state.value = state.value.copy(screen = screen, selected = selected, error = null)
    }

    fun reveal(id: String) {
        hideSecret()
        val current = leases.current()
        val epoch = leases.epoch()
        val request = revealGeneration.get()
        viewModelScope.launch {
            var secret: ByteArray? = null
            try {
                withContext(Dispatchers.IO) {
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
        preferences.edit().putString("theme", when (dark) { true -> "dark"; false -> "light"; null -> "system" }).apply()
        state.value = state.value.copy(darkTheme = dark)
    }

    fun lock() {
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        val current = leases.lock()
        state.value = lockedState()
        if (current > 0) cleanupScope.launch {
            runCatching { NativeBridge.close(current) }
        }
    }

    fun refreshLockedState() {
        if (leases.current() <= 0 && !state.value.busy) state.value = lockedState()
    }

    override fun onCleared() {
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        val current = leases.lock()
        if (current > 0) cleanupScope.launch {
            runCatching { NativeBridge.close(current) }
        }
        cleanupJob.complete()
        super.onCleared()
    }
}
