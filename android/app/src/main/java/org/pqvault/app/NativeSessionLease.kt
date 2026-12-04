package org.pqvault.app

import java.util.concurrent.atomic.AtomicLong

/** Secret ownership is independent of any external document IO lock. */
class NativeSessionLease {
    private val guard = Any()
    private val generation = AtomicLong(0)
    private var handle = 0L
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
        if (generation.get() != epoch || handle != 0L || native <= 0L) false
        else { handle = native; true }
    }

    fun clear(native: Long) = synchronized(guard) {
        if (handle == native) handle = 0L
    }

    /** Wipe input and reject old requests while retaining an established session for its grace period. */
    fun invalidatePending() = synchronized(guard) {
        generation.incrementAndGet()
        password?.fill(0)
        password = null
    }

    /** Invalidate pending registration, wipe waiting input, and return the handle to close. */
    fun lock(): Long = synchronized(guard) {
        generation.incrementAndGet()
        password?.fill(0)
        password = null
        val previous = handle
        handle = 0L
        previous
    }
}
