package org.pqvault.app

import android.app.Application
import android.util.AtomicFile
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

enum class Screen { Unlock, Entries, Detail, Edit, Settings }

data class EntryView(
    val id: String, val title: String, val username: String, val url: String,
    val notes: String, val category: String?, val createdAt: Long, val modifiedAt: Long
)

data class VaultUiState(
    val screen: Screen = Screen.Unlock,
    val hasVault: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val entries: List<EntryView> = emptyList(),
    val categories: Map<String, String> = emptyMap(),
    val selected: String? = null,
    val revealed: ByteArray? = null,
    val darkTheme: Boolean? = null,
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val vaultFile = File(application.filesDir, "vault.pqv")
    private val file = AtomicFile(vaultFile)
    private val preferences = application.getSharedPreferences("appearance", 0)
    private val generation = AtomicLong(0)
    private val revealGeneration = AtomicLong(0)
    private val handle = AtomicLong(0)
    private val operation = Mutex()
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(Dispatchers.IO + cleanupJob)
    private val state = MutableStateFlow(lockedState())
    val ui = state.asStateFlow()

    private fun vaultExists() = vaultFile.exists() || File(vaultFile.path + ".bak").exists()

    private fun lockedState() = VaultUiState(
        hasVault = vaultExists(),
        darkTheme = when (preferences.getString("theme", "system")) {
            "dark" -> true; "light" -> false; else -> null
        }
    )

    fun unlock(password: ByteArray) {
        if (state.value.busy) { password.fill(0); return }
        val epoch = generation.get()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            var opened = 0L
            try {
                val next = withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (generation.get() != epoch) return@withLock null
                        val existing = vaultExists()
                        opened = if (existing) {
                            file.openRead().use { input ->
                                // Bound before reading; native format has an independent cap.
                                require(input.channel.size() <= 32L * 1024 * 1024)
                                NativeBridge.unlock(input.readBytes(), password)
                            }
                        } else {
                            NativeBridge.create(password)
                        }
                        if (generation.get() != epoch) { NativeBridge.close(opened); opened = 0; return@withLock null }
                        if (!existing) persist(opened)
                        // Auxiliary key is reserved for later opt-in device-bound protection.
                        // Failure does not block portable master-password recovery.
                        runCatching { DeviceKey.provision() }
                        readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true, busy = false))
                    }
                }
                if (next != null && generation.get() == epoch) {
                    handle.set(opened)
                    state.value = next
                } else if (opened != 0L) {
                    withContext(NonCancellable + Dispatchers.IO) { NativeBridge.close(opened) }
                }
            } catch (_: Exception) {
                if (opened != 0L) withContext(NonCancellable + Dispatchers.IO) { runCatching { NativeBridge.close(opened) } }
                if (generation.get() == epoch) state.value = lockedState().copy(error = "Не удалось открыть хранилище. Проверьте пароль и файл.")
            } finally { password.fill(0) }
        }
    }

    private fun persist(current: Long) {
        val encrypted = NativeBridge.save(current)
        val output = file.startWrite()
        try { output.write(encrypted); file.finishWrite(output) }
        catch (e: Exception) { file.failWrite(output); throw e }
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
        val current = handle.get()
        if (current <= 0) { cleanup(); return }
        val epoch = generation.get()
        hideSecret()
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (generation.get() != epoch || handle.get() != current) return@withLock null
                        action(current)
                        persist(current)
                        readSnapshot(current, state.value.copy(screen = Screen.Entries, selected = null))
                    }
                }
                if (generation.get() == epoch && next != null) state.value = next
            } catch (_: Exception) {
                if (generation.get() == epoch) {
                    // Discard native mutations if persistence fails; reopen the intact disk file.
                    lock()
                    state.value = state.value.copy(error = "Изменение не сохранено. Откройте хранилище заново.")
                }
            } finally { cleanup() }
        }
    }

    fun saveEntry(existing: EntryView?, title: String, username: String, password: ByteArray, url: String, notes: String, categoryName: String) {
        if (title.isBlank() || (existing == null && password.isEmpty())) {
            password.fill(0)
            state.value = state.value.copy(error = "Укажите название и пароль.")
            return
        }
        if (state.value.busy || handle.get() <= 0) { password.fill(0); return }
        mutate(cleanup = { password.fill(0) }) { current ->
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
        if (handle.get() <= 0 || state.value.busy) return
        hideSecret()
        state.value = state.value.copy(screen = screen, selected = selected, error = null)
    }

    fun reveal(id: String) {
        hideSecret()
        val current = handle.get()
        val epoch = generation.get()
        val request = revealGeneration.get()
        viewModelScope.launch {
            var secret: ByteArray? = null
            try {
                withContext(Dispatchers.IO) {
                    operation.withLock {
                        if (generation.get() == epoch && revealGeneration.get() == request) {
                            // Own the buffer before crossing a cancellable context boundary.
                            secret = NativeBridge.reveal(current, id)
                        }
                    }
                }
                if (secret != null && generation.get() == epoch && revealGeneration.get() == request && state.value.screen == Screen.Detail && state.value.selected == id) {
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
        generation.incrementAndGet()
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        val current = handle.getAndSet(0)
        state.value = lockedState()
        if (current > 0) cleanupScope.launch {
            operation.withLock { runCatching { NativeBridge.close(current) } }
        }
    }

    fun refreshLockedState() {
        if (handle.get() <= 0 && !state.value.busy) state.value = lockedState()
    }

    override fun onCleared() {
        generation.incrementAndGet()
        revealGeneration.incrementAndGet()
        state.value.revealed?.fill(0)
        val current = handle.getAndSet(0)
        if (current > 0) cleanupScope.launch {
            operation.withLock { runCatching { NativeBridge.close(current) } }
        }
        cleanupJob.complete()
        super.onCleared()
    }
}
