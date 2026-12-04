package org.pqvault.app

import java.util.UUID

/** Stopping one Activity must not revoke another Activity's clipboard access. */
class ForegroundOwners {
    private val owners = mutableSetOf<Any>()
    @Synchronized fun set(owner: Any, active: Boolean) {
        if (active) owners.add(owner) else owners.remove(owner)
    }
    @Synchronized fun isActive(): Boolean = owners.isNotEmpty()
}

data class GeneratorOptions(
    val length: Int = 20,
    val lowercase: Boolean = true,
    val uppercase: Boolean = true,
    val digits: Boolean = true,
    val special: Boolean = true,
) {
    val types: Int get() = (if (lowercase) 1 else 0) or (if (uppercase) 2 else 0) or
        (if (digits) 4 else 0) or (if (special) 8 else 0)

    fun validationError(): String? = when {
        length !in 1..30 -> "Оберіть довжину від 1 до 30 символів."
        types == 0 -> "Увімкніть хоча б один тип символів."
        length < Integer.bitCount(types) -> "Довжина має бути не меншою за кількість увімкнених типів (${Integer.bitCount(types)})."
        else -> null
    }
}

/** Owns JNI results before crossing cancellable dispatch boundaries. No saved state. */
class SecretBuffer {
    private var generation = 0L
    private var bytes: ByteArray? = null

    @Synchronized fun begin(): Long { clear(); return generation }
    @Synchronized fun isCurrent(request: Long): Boolean = request == generation
    @Synchronized fun complete(request: Long, result: ByteArray): Boolean {
        if (request != generation) { result.fill(0); return false }
        bytes?.fill(0); bytes = result
        return true
    }
    @Synchronized fun read(request: Long, action: (ByteArray) -> Unit): Boolean {
        val current = bytes ?: return false
        if (request != generation) return false
        action(current)
        return true
    }
    @Synchronized fun consume(request: Long, action: (ByteArray) -> Unit): Boolean {
        val current = bytes ?: return false
        if (request != generation) return false
        bytes = null; generation++
        try { action(current) } finally { current.fill(0) }
        return true
    }
    @Synchronized fun discard(request: Long) { if (request == generation) clear() }
    @Synchronized fun clear() { generation++; bytes?.fill(0); bytes = null }
}

enum class ClipboardClearResult { Cleared, Replaced, Unavailable }

interface PasswordClipboardPort {
    fun write(bytes: ByteArray, marker: String): Boolean
    fun clearIfOwned(marker: String): ClipboardClearResult
}

/** Retains only a unique clip marker and monotonic deadline, never password text. */
class PasswordClipboard(
    private val port: PasswordClipboardPort,
    private val now: () -> Long,
    private val schedule: (Long, () -> Unit) -> Unit,
) {
    private data class Pending(val marker: String, val deadline: Long)
    private var pending: Pending? = null

    @Synchronized fun copy(bytes: ByteArray): Boolean {
        try {
            val marker = UUID.randomUUID().toString()
            if (!port.write(bytes, marker)) return false
            pending = Pending(marker, now() + 30_000L)
            schedule(30_000L) { expire(marker) }
            return true
        } finally { bytes.fill(0) }
    }

    @Synchronized private fun expire(marker: String) {
        val current = pending ?: return
        if (current.marker != marker || now() < current.deadline) return
        if (port.clearIfOwned(marker) != ClipboardClearResult.Unavailable) pending = null
    }

    @Synchronized fun retryExpired() { pending?.let { expire(it.marker) } }
}
