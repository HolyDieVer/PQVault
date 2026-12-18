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
    override fun enroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray {
        password.fill(0)
        throw IllegalStateException("Biometric PQC authorization unavailable")
    }
    override fun unlock(data: ByteArray, material: ByteArray): Long {
        material.fill(0)
        throw IllegalStateException("Biometric PQC authorization unavailable")
    }
    override fun close(handle: Long) = NativeBridge.close(handle)
}

/** Blocking platform work is detached from lifecycle callers; queued tasks own no plaintext. */
internal object BiometricPlatformWork {
    val executor: java.util.concurrent.Executor = java.util.concurrent.Executors.newFixedThreadPool(4) { task ->
        Thread(task, "pqvault-biometric-platform").apply { isDaemon = true }
    }
}

/** Owns all pending plaintext, including during blocking platform and queued IO work. */
class BiometricUnlock(
    private val slots: BiometricSlots,
    private val keys: BiometricKeys,
    private val native: BiometricNative,
    private val cleanup: java.util.concurrent.Executor = BiometricPlatformWork.executor,
) {
    class Request internal constructor(val id: String, internal val current: () -> Boolean, internal var password: ByteArray?) {
        val enrolling = password != null
        @Volatile var stage = BiometricStage.FileRead
            internal set
        internal var material: ByteArray? = null
        internal var cipher: Cipher? = null
        internal var data: ByteArray? = null
        internal var header: ByteArray? = null
        internal var slot: BiometricSlot? = null
        internal var newKey: ByteArray? = null
        internal var started = false
    }
    private val guard = Any()
    private var active: Request? = null

    fun begin(id: String, password: ByteArray? = null, current: () -> Boolean): Request {
        try { BiometricSlotStorage.locator(id) }
        catch (error: Exception) { password?.fill(0); throw error }
        var prior: ByteArray? = null
        val request = synchronized(guard) {
            prior = active?.let(::clearLocked)
            Request(id, current, password).also { active = it }
        }
        deleteDetached(prior)
        return request
    }
    private fun valid(request: Request) = active === request && request.current()
    private fun requireCurrent(request: Request) { check(valid(request)) { "Biometric operation invalidated" } }
    private fun claimPreparation(request: Request) {
        requireCurrent(request)
        check(!request.started)
        request.started = true
    }
    private fun deleteDetached(id: ByteArray?) {
        if (id != null) cleanup.execute { runCatching { keys.delete(id) } }
    }

    fun prepareEnrollment(request: Request, handle: Long, data: ByteArray): Cipher {
        val password = synchronized(guard) {
            claimPreparation(request)
            request.password ?: error("Fresh master required")
        }
        // Native and Keystore work must never prevent cancellation from wiping owned inputs.
        request.stage = BiometricStage.MasterVerification
        val material = try { native.enroll(handle, data, password) }
        finally { synchronized(guard) { password.fill(0); if (request.password === password) request.password = null } }
        var encryption: BiometricEncryption? = null
        var keyOwned = false
        try {
            request.stage = BiometricStage.MaterialValidation
            val context = synchronized(guard) {
                requireCurrent(request)
                request.material = material
                require(data.size >= 48)
                data.copyOfRange(0, 48).also { BiometricSlot.validateMaterial(material, it) }
            }
            request.stage = BiometricStage.KeyGeneration
            val created = keys.create() // Only after complete fresh native master/file/handle proof.
            encryption = created
            synchronized(guard) {
                requireCurrent(request)
                request.newKey = created.keyId.copyOf()
                keyOwned = true
            }
            val header = BiometricSlot.header(created.keyId, context, created.cipher.iv)
            return synchronized(guard) {
                requireCurrent(request)
                request.header = header; request.cipher = created.cipher
                created.cipher
            }
        } catch (error: Exception) {
            // A key returned after cancellation was never adopted by the request.
            if (!keyOwned) deleteDetached(encryption?.keyId?.copyOf())
            material.fill(0)
            finish(request)
            throw error
        }
    }

    fun prepareUnlock(request: Request, data: ByteArray): Cipher {
        synchronized(guard) { claimPreparation(request); check(request.password == null) }
        request.stage = BiometricStage.SlotRead
        val slot = slots.read(request.id) ?: throw BiometricFailure(BiometricStage.SlotRead, BiometricProblem.MissingKey)
        request.stage = BiometricStage.ContextValidation
        require(data.size >= 48 && slot.context.contentEquals(data.copyOfRange(0, 48)))
        synchronized(guard) { requireCurrent(request) }
        request.stage = BiometricStage.CipherInit
        val cipher = keys.decrypt(slot) // Blocking lookup/init is outside the cancellation guard.
        return synchronized(guard) {
            requireCurrent(request)
            request.data = data; request.slot = slot; request.cipher = cipher
            cipher
        }
    }

    private fun takeCipher(request: Request, returned: Cipher?): Cipher {
        requireCurrent(request)
        val expected = request.cipher ?: error("Missing biometric operation")
        check(returned === expected) { "Expected original CryptoObject cipher" }
        request.cipher = null // A callback cannot consume the operation twice.
        return expected
    }

    fun completeEnrollment(request: Request, returned: Cipher?): Boolean {
        val operation = synchronized(guard) {
            Triple(takeCipher(request, returned), request.material ?: error("Missing material"), request.header ?: error("Missing header"))
        }
        val material = operation.second
        val encrypted = try {
            // AndroidKeyStore updateAad requires the per-use auth token, just like doFinal.
            // Before prompt success it can cache a missing-auth error and poison the Cipher.
            request.stage = BiometricStage.Aad
            operation.first.updateAAD(BiometricSlot.aad(operation.third))
            synchronized(guard) { requireCurrent(request) }
            request.stage = BiometricStage.Encrypt
            val ciphertext = operation.first.doFinal(material)
            require(ciphertext.size == 112)
            synchronized(guard) { requireCurrent(request) }
            operation.third + ciphertext
        } finally {
            synchronized(guard) { material.fill(0); if (request.material === material) request.material = null }
        }
        request.stage = BiometricStage.SlotWrite
        val staging = slots.stage(request.id, encrypted)
        try {
            val prior = runCatching { slots.read(request.id)?.keyId }.getOrNull()
            synchronized(guard) {
                requireCurrent(request)
                slots.commit(request.id, staging)
                request.newKey = null // Committed key belongs to the completed encrypted slot.
            }
            deleteDetached(prior) // Binder deletion must not extend the atomic publication guard.
            return true
        } finally { staging.delete() }
    }

    fun completeUnlock(request: Request, returned: Cipher?): Long {
        val operation = synchronized(guard) {
            Triple(takeCipher(request, returned), request.slot ?: error("Missing slot"), request.data ?: error("Missing file"))
        }
        // A provider can return plaintext after cancellation. Adopt only while current;
        // otherwise wipe that returned original array immediately, before native use.
        request.stage = BiometricStage.Aad
        operation.first.updateAAD(BiometricSlot.aad(operation.second.header))
        synchronized(guard) { requireCurrent(request) }
        request.stage = BiometricStage.Decrypt
        val material = operation.first.doFinal(operation.second.ciphertext)
        var opened = 0L
        try {
            synchronized(guard) {
                requireCurrent(request)
                request.material = material
                BiometricSlot.validateMaterial(material, operation.second.context)
            }
            synchronized(guard) { requireCurrent(request) }
            request.stage = BiometricStage.NativeOpen
            opened = native.unlock(operation.third, material)
            synchronized(guard) { requireCurrent(request); check(opened > 0) }
            return opened
        } catch (error: Exception) {
            if (opened > 0) runCatching { native.close(opened) }
            throw error
        } finally {
            synchronized(guard) { material.fill(0); if (request.material === material) request.material = null }
        }
    }

    /** Only short local admission actions belong here, after native and snapshot validation. */
    fun accept(request: Request, action: () -> Unit): Boolean = synchronized(guard) {
        if (!valid(request)) false else { action(); true }
    }
    private fun clearLocked(request: Request): ByteArray? {
        request.password?.fill(0); request.password = null
        request.material?.fill(0); request.material = null
        request.cipher = null; request.data = null; request.header = null; request.slot = null
        return request.newKey.also { request.newKey = null }
    }
    fun finish(request: Request) {
        val key = synchronized(guard) {
            // Explicit original-array wiping retained for optimized DEX verification.
            request.password?.fill(0); request.material?.fill(0)
            clearLocked(request).also { if (active === request) active = null }
        }
        deleteDetached(key)
    }
    fun cancel() {
        val key = synchronized(guard) {
            active?.let { request ->
                request.password?.fill(0); request.material?.fill(0)
                clearLocked(request)
            }.also { active = null }
        }
        deleteDetached(key)
    }
    fun disable(id: String) {
        cancel()
        val key = runCatching { slots.read(id)?.keyId }.getOrNull()
        slots.delete(id)
        deleteDetached(key)
    }
}
