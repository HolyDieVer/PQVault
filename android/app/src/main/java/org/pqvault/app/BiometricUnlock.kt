package org.pqvault.app

import javax.crypto.Cipher

// Platform classes are isolated from the password-only startup path on API26–29.
data class BiometricEncryption(val keyId: ByteArray, val cipher: Cipher)
interface BiometricKeys {
    fun create(): BiometricEncryption
    fun decrypt(slot: BiometricSlot): Cipher
    fun delete(id: ByteArray)
}
interface BiometricNative {
    fun enroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray
    fun unlock(data: ByteArray, material: ByteArray): Long
    fun close(handle: Long)
}
internal object JniBiometricNative : BiometricNative {
    override fun enroll(handle: Long, data: ByteArray, password: ByteArray) = NativeBridge.biometricEnroll(handle, data, password)
    override fun unlock(data: ByteArray, material: ByteArray) = NativeBridge.biometricUnlock(data, material)
    override fun close(handle: Long) = NativeBridge.close(handle)
}

/** Owns all pending plaintext, including between a prompt callback and queued IO work. */
class BiometricUnlock(private val slots: BiometricSlots, private val keys: BiometricKeys, private val native: BiometricNative) {
    class Request internal constructor(val id: String, internal val current: () -> Boolean, internal var password: ByteArray?) {
        internal var material: ByteArray? = null
        internal var cipher: Cipher? = null
        internal var data: ByteArray? = null
        internal var header: ByteArray? = null
        internal var slot: BiometricSlot? = null
        internal var newKey: ByteArray? = null
    }
    private val guard = Any()
    private var active: Request? = null

    fun begin(id: String, password: ByteArray? = null, current: () -> Boolean): Request = synchronized(guard) {
        cancel()
        try { BiometricSlotStorage.locator(id) }
        catch (error: Exception) { password?.fill(0); throw error }
        Request(id, current, password).also { active = it }
    }
    private fun valid(request: Request) = active === request && request.current()
    private fun requireCurrent(request: Request) { check(valid(request)) { "Biometric operation invalidated" } }

    fun prepareEnrollment(request: Request, handle: Long, data: ByteArray): Cipher {
        val password = synchronized(guard) {
            requireCurrent(request)
            check(request.cipher == null && request.material == null)
            request.password ?: error("Fresh master required")
        }
        // Native verifies both the current handle/file context and freshly entered master.
        // Never hold the guard during native work: lock must wipe waiting JVM input immediately.
        val material = try { native.enroll(handle, data, password) }
        finally { synchronized(guard) { password.fill(0); if (request.password === password) request.password = null } }
        return synchronized(guard) {
            try {
                requireCurrent(request)
                require(data.size >= 48)
                val context = data.copyOfRange(0, 48)
                BiometricSlot.validateMaterial(material, context)
                request.material = material
                val encryption = keys.create() // Only after the complete native fresh-master proof.
                request.newKey = encryption.keyId
                val header = BiometricSlot.header(encryption.keyId, context, encryption.cipher.iv)
                encryption.cipher.updateAAD(BiometricSlot.aad(header))
                request.header = header; request.cipher = encryption.cipher
                encryption.cipher
            } catch (error: Exception) { material.fill(0); throw error }
        }
    }

    fun prepareUnlock(request: Request, data: ByteArray): Cipher = synchronized(guard) {
        requireCurrent(request)
        check(request.cipher == null && request.material == null && request.password == null)
        val slot = slots.read(request.id) ?: error("Master required")
        require(data.size >= 48 && slot.context.contentEquals(data.copyOfRange(0, 48)))
        val cipher = keys.decrypt(slot) // Never creates or replaces an existing key.
        cipher.updateAAD(BiometricSlot.aad(slot.header))
        request.data = data; request.slot = slot; request.cipher = cipher
        cipher
    }

    private fun takeCipher(request: Request, returned: Cipher?): Cipher {
        requireCurrent(request)
        val expected = request.cipher ?: error("Missing biometric operation")
        check(returned === expected) { "Expected original CryptoObject cipher" }
        request.cipher = null // A callback cannot consume the operation twice.
        return expected
    }

    fun completeEnrollment(request: Request, returned: Cipher?): Boolean {
        val encrypted = synchronized(guard) {
            val cipher = takeCipher(request, returned)
            val material = request.material ?: error("Missing material")
            try {
                val ciphertext = cipher.doFinal(material)
                require(ciphertext.size == 112)
                request.header!! + ciphertext
            } finally { material.fill(0); request.material = null }
        }
        val staging = slots.stage(request.id, encrypted)
        try {
            return synchronized(guard) {
                requireCurrent(request)
                val prior = runCatching { slots.read(request.id)?.keyId }.getOrNull()
                slots.commit(request.id, staging)
                request.newKey = null // Committed key now belongs to the completed encrypted slot.
                prior?.let { runCatching { keys.delete(it) } }
                true
            }
        } finally { staging.delete() }
    }

    fun completeUnlock(request: Request, returned: Cipher?): Long {
        val material = synchronized(guard) {
            val cipher = takeCipher(request, returned)
            val slot = request.slot ?: error("Missing slot")
            val plaintext = cipher.doFinal(slot.ciphertext)
            try { BiometricSlot.validateMaterial(plaintext, slot.context) }
            catch (error: Exception) { plaintext.fill(0); throw error }
            request.material = plaintext
            plaintext
        }
        var opened = 0L
        try {
            val data = synchronized(guard) { requireCurrent(request); request.data ?: error("Missing file") }
            opened = native.unlock(data, material)
            synchronized(guard) { requireCurrent(request); check(opened > 0) }
            return opened
        } catch (error: Exception) {
            if (opened > 0) runCatching { native.close(opened) }
            throw error
        } finally {
            synchronized(guard) { material.fill(0); if (request.material === material) request.material = null }
        }
    }

    /** Snapshot and native validation must succeed before the VM invokes this admission gate. */
    fun accept(request: Request, action: () -> Unit): Boolean = synchronized(guard) {
        if (!valid(request)) false else { action(); true }
    }
    fun finish(request: Request) = synchronized(guard) {
        request.password?.fill(0); request.password = null
        request.material?.fill(0); request.material = null
        request.cipher = null; request.data = null; request.header = null; request.slot = null
        request.newKey?.let { runCatching { keys.delete(it) } }; request.newKey = null
        if (active === request) active = null
    }
    fun cancel() = synchronized(guard) {
        active?.let { request ->
            request.password?.fill(0); request.password = null
            request.material?.fill(0); request.material = null
            finish(request)
        }
        active = null
    }
    fun disable(id: String) = synchronized(guard) {
        cancel()
        val key = runCatching { slots.read(id)?.keyId }.getOrNull()
        slots.delete(id)
        key?.let(keys::delete)
    }
}
