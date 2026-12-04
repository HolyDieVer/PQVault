package org.pqvault.app

object AutoLockSettings {
    const val DEFAULT_SECONDS = 30
    const val MAX_SECONDS = 300
    fun storedSeconds(value: Int): Int = value.takeIf { it in 0..MAX_SECONDS } ?: DEFAULT_SECONDS
    fun parseSeconds(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 0..MAX_SECONDS }
}

/** Main-thread deadline policy. No secrets; elapsed time includes device sleep. */
class BackgroundAutoLock(
    private val now: () -> Long,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val lock: () -> Unit,
) {
    private var generation = 0L
    private var deadline: Long? = null
    fun background(seconds: Int = AutoLockSettings.DEFAULT_SECONDS) {
        cancel()
        val delay = AutoLockSettings.storedSeconds(seconds) * 1_000L
        if (delay == 0L) { lock(); return }
        deadline = now() + delay
        val request = generation
        schedule(delay) { expire(request) }
    }
    private fun expire(request: Long) {
        val at = deadline ?: return
        if (request != generation) return
        val remaining = at - now()
        if (remaining > 0) { schedule(remaining) { expire(request) }; return }
        cancel(); lock()
    }
    /** Enforce elapsed deadlines before allowing an unlocked UI to resume. */
    fun foreground() {
        val expired = deadline?.let { now() >= it } == true
        cancel()
        if (expired) lock()
    }
    fun cancel() { generation++; deadline = null }
}
