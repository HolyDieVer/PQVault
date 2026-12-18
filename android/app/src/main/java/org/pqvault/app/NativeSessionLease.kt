package org.pqvault.app

import java.util.concurrent.atomic.AtomicLong

/** Secret ownership is independent of any external document IO lock. */
class NativeSessionLease(private val closeKey: (Long) -> Unit) {
    private val guard = Any()
    private val generation = AtomicLong(0)
    private var handle = 0L
    private var keyHandle = 0L
    private var password: ByteArray? = null

    fun epoch(): Long = generation.get()
    fun current(): Long = synchronized(guard) { handle }

    fun beginPassword(bytes: ByteArray): Long = synchronized(guard) {
        password?.fill(0)
        password = bytes
        generation.get()
    }

    fun finishPassword(bytes: ByteArray) = synchronized(guard) {
        bytes.fill(0)
        if (password === bytes) password = null
    }

    fun register(native: Long, epoch: Long): Boolean = synchronized(guard) {
        if (generation.get() != epoch || handle != 0L || keyHandle != 0L || native <= 0L) false
        else { handle = native; true }
    }

    /** Adopt a pending key or close a rejected positive handle, without closing an owned duplicate. */
    fun registerKey(native: Long, epoch: Long): Boolean {
        var rejected = 0L
        val registered = synchronized(guard) {
            if (native <= 0L) false
            else if (generation.get() != epoch || handle != 0L || keyHandle != 0L) {
                if (keyHandle != native) rejected = native
                false
            } else { keyHandle = native; true }
        }
        if (rejected > 0L) closeKey(rejected)
        return registered
    }

    /** Rust create/unlock consumes the key. Detach it before registering the resulting vault. */
    fun clearKey(native: Long) = synchronized(guard) {
        if (keyHandle == native) keyHandle = 0L
    }

    fun clear(native: Long) = synchronized(guard) {
        if (handle == native) handle = 0L
    }

    /** Wipe input and reject old requests while retaining an established session for its grace period. */
    fun invalidatePending() {
        val pendingKey = synchronized(guard) { invalidatePendingLocked() }
        if (pendingKey > 0L) closeKey(pendingKey)
    }

    /** Invalidate pending registration, wipe waiting input, and return the handle to close. */
    fun lock(): Long {
        val (previous, pendingKey) = synchronized(guard) {
            val pending = invalidatePendingLocked()
            val previous = handle
            handle = 0L
            previous to pending
        }
        if (pendingKey > 0L) closeKey(pendingKey)
        return previous
    }

    private fun invalidatePendingLocked(): Long {
        generation.incrementAndGet()
        password?.fill(0)
        password = null
        val previous = keyHandle
        keyHandle = 0L
        return previous
    }
}
