package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import javax.crypto.CipherSpi
import javax.crypto.spec.SecretKeySpec
import java.security.AlgorithmParameters
import java.security.Key
import java.security.Provider
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec

class BiometricUnlockTest {
    private fun context() = ByteArray(48) { (it + 1).toByte() }
    private fun material(context: ByteArray) = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN)
        .put("PQBIOKEY".toByteArray()).putShort(1).putShort(1).putShort(1).putShort(1)
        .put(context).put(ByteArray(32) { 7 }).array()
    private fun rejected(action: () -> Unit) {
        try { action(); fail("Rejected operation succeeded") } catch (_: IllegalArgumentException) { }
        catch (_: IllegalStateException) { } catch (_: java.security.GeneralSecurityException) { }
    }
    private class Keys : BiometricKeys {
        val keys = mutableMapOf<String, SecretKey>()
        var creates = 0
        val deleted = mutableListOf<String>()
        override fun create(): BiometricEncryption {
            creates++
            val id = ByteArray(16) { (creates + it).toByte() }
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            keys[BiometricSlot.keyHex(id)] = key
            return BiometricEncryption(id, Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) })
        }
        override fun decrypt(slot: BiometricSlot): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, keys.getValue(BiometricSlot.keyHex(slot.keyId)), GCMParameterSpec(128, slot.iv))
        }
        override fun delete(id: ByteArray) { deleted += BiometricSlot.keyHex(id); keys.remove(BiometricSlot.keyHex(id)) }
    }
    private class Native(val material: ByteArray) : BiometricNative {
        var enrolls = 0; var opens = 0; val closed = mutableListOf<Long>()
        var onEnroll: (() -> Unit)? = null; var onOpen: (() -> Unit)? = null
        var failMaster = false
        override fun enroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray {
            enrolls++; password.fill(0); onEnroll?.invoke()
            check(!failMaster) { "Wrong master" }
            return material
        }
        override fun unlock(data: ByteArray, material: ByteArray): Long {
            opens++; material.fill(0); onOpen?.invoke(); return 7
        }
        override fun close(handle: Long) { closed += handle }
    }
    private class Fixture {
        val dir = Files.createTempDirectory("pqvault-biometrics-").toFile()
        val storage = BiometricSlotStorage(dir)
        val keys = Keys(); val context = ByteArray(48) { (it + 1).toByte() }
        val bytes = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN).put("PQBIOKEY".toByteArray())
            .putShort(1).putShort(1).putShort(1).putShort(1).put(context).put(ByteArray(32) { 7 }).array()
        val native = Native(bytes)
        val controller = BiometricUnlock(storage, keys, native, java.util.concurrent.Executor { it.run() })
        var current = true
        fun begin(password: ByteArray? = null) = controller.begin("content://vault/1", password) { current }
        fun enroll(): BiometricSlot {
            val request = begin(byteArrayOf(1))
            val cipher = controller.prepareEnrollment(request, 3, context)
            assertTrue(controller.completeEnrollment(request, cipher))
            controller.finish(request)
            return storage.read("content://vault/1")!!
        }
        fun clean() { dir.deleteRecursively() }
    }

    /** Real JCE GCM result, paused inside the Cipher provider before returning it. */
    private class PausingSpi(val delegate: Cipher, private val authBound: Boolean = false,
        private val pause: Boolean = true, private val pauseAad: Boolean = false) : CipherSpi() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val aadEntered = CountDownLatch(1); val aadRelease = CountDownLatch(1)
        val output = AtomicReference<ByteArray?>()
        var authenticated = false
        private var poisoned = false
        override fun engineSetMode(mode: String) = Unit
        override fun engineSetPadding(padding: String) = Unit
        override fun engineGetBlockSize() = delegate.blockSize
        override fun engineGetOutputSize(inputLen: Int) = delegate.getOutputSize(inputLen)
        override fun engineGetIV(): ByteArray = delegate.iv
        override fun engineGetParameters(): AlgorithmParameters? = delegate.parameters
        override fun engineInit(opmode: Int, key: Key, random: SecureRandom?) = Unit
        override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameters?, random: SecureRandom?) = Unit
        override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int): ByteArray? = delegate.update(input, inputOffset, inputLen)
        override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int) =
            delegate.update(input, inputOffset, inputLen, output, outputOffset)
        override fun engineUpdateAAD(input: ByteArray, inputOffset: Int, inputLen: Int) {
            // AndroidKeyStore caches updateAad's missing-auth error until doFinal.
            if (authBound && !authenticated) { poisoned = true; return }
            if (pauseAad) { aadEntered.countDown(); check(aadRelease.await(10, TimeUnit.SECONDS)) }
            delegate.updateAAD(input, inputOffset, inputLen)
        }
        override fun engineDoFinal(input: ByteArray, inputOffset: Int, inputLen: Int): ByteArray {
            check(!poisoned && (!authBound || authenticated)) { "Synthetic auth-bound operation rejected" }
            val result = delegate.doFinal(input, inputOffset, inputLen)
            output.set(result); entered.countDown()
            if (pause) check(release.await(10, TimeUnit.SECONDS))
            return result
        }
        override fun engineDoFinal(input: ByteArray, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int): Int {
            val result = engineDoFinal(input, inputOffset, inputLen)
            result.copyInto(output, outputOffset)
            return result.size
        }
    }
    @Suppress("DEPRECATION")
    private class PausingCipher(spi: PausingSpi, mode: Int) : Cipher(spi,
        object : Provider("PQVaultTest", 1.0, "Synthetic pausing JCE wrapper") {}, "AES/GCM/NoPadding") {
        init { init(mode, SecretKeySpec(ByteArray(32), "AES")) }
    }

    @Test fun enrollmentDefersAuthBoundAadUntilAfterThePromptAuthorizesTheOriginalCipher() {
        val f = Fixture(); lateinit var spi: PausingSpi
        val keys = object : BiometricKeys by f.keys {
            override fun create(): BiometricEncryption {
                val encryption = f.keys.create()
                spi = PausingSpi(encryption.cipher, authBound = true, pause = false)
                return BiometricEncryption(encryption.keyId, PausingCipher(spi, Cipher.ENCRYPT_MODE))
            }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native, java.util.concurrent.Executor { it.run() })
        val request = controller.begin("content://vault/1", byteArrayOf(7)) { true }
        try {
            val original = controller.prepareEnrollment(request, 3, f.context)
            spi.authenticated = true // The platform token arrives only with prompt success.
            assertTrue(controller.completeEnrollment(request, original))
            assertEquals(204, f.storage.read("content://vault/1")!!.encode().size)
            assertTrue(f.bytes.all { it == 0.toByte() })
        } finally { controller.finish(request); f.clean() }
    }

    @Test fun unlockDefersAuthBoundAadUntilAfterThePromptAuthorizesTheOriginalCipher() {
        val f = Fixture(); lateinit var spi: PausingSpi
        f.enroll()
        val keys = object : BiometricKeys by f.keys {
            override fun decrypt(slot: BiometricSlot): Cipher {
                spi = PausingSpi(f.keys.decrypt(slot), authBound = true, pause = false)
                return PausingCipher(spi, Cipher.DECRYPT_MODE)
            }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native, java.util.concurrent.Executor { it.run() })
        val request = controller.begin("content://vault/1") { true }
        try {
            val original = controller.prepareUnlock(request, f.context)
            spi.authenticated = true
            assertEquals(7L, controller.completeUnlock(request, original))
            assertEquals(1, f.native.opens)
            assertTrue(f.bytes.all { it == 0.toByte() })
        } finally { controller.finish(request); f.clean() }
    }

    @Test fun blockingPostAuthAadCannotDelayCancellationWipeOrReachDoFinal() {
        for (enrolling in listOf(true, false)) {
            val f = Fixture(); lateinit var spi: PausingSpi
            if (!enrolling) f.enroll()
            val keys = object : BiometricKeys by f.keys {
                override fun create(): BiometricEncryption {
                    val encryption = f.keys.create()
                    spi = PausingSpi(encryption.cipher, authBound = true, pause = false, pauseAad = true)
                    return BiometricEncryption(encryption.keyId, PausingCipher(spi, Cipher.ENCRYPT_MODE))
                }
                override fun decrypt(slot: BiometricSlot): Cipher {
                    spi = PausingSpi(f.keys.decrypt(slot), authBound = true, pause = false, pauseAad = true)
                    return PausingCipher(spi, Cipher.DECRYPT_MODE)
                }
            }
            val controller = BiometricUnlock(f.storage, keys, f.native)
            val before = f.storage.read("content://vault/1")?.encode()
            val request = controller.begin("content://vault/1", if (enrolling) byteArrayOf(7) else null) { true }
            val cipher = if (enrolling) controller.prepareEnrollment(request, 3, f.context)
                else controller.prepareUnlock(request, f.context)
            spi.authenticated = true
            val failure = AtomicReference<Throwable?>(); val cancelled = CountDownLatch(1)
            val worker = thread(isDaemon = true) {
                try {
                    if (enrolling) controller.completeEnrollment(request, cipher)
                    else controller.completeUnlock(request, cipher)
                } catch (error: Throwable) { failure.set(error) }
            }
            var canceller: Thread? = null
            try {
                assertTrue(spi.aadEntered.await(5, TimeUnit.SECONDS))
                canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
                assertTrue("Cancellation waited for auth-bound AAD", cancelled.await(1, TimeUnit.SECONDS))
                assertTrue(f.bytes.all { it == 0.toByte() })
                spi.aadRelease.countDown(); worker.join(5000)
                assertFalse(worker.isAlive); assertNotNull(failure.get())
                assertNull("A stale operation reached doFinal", spi.output.get())
                assertEquals(0, f.native.opens)
                assertArrayEquals(before, f.storage.read("content://vault/1")?.encode())
            } finally {
                spi.aadRelease.countDown(); worker.join(5000); canceller?.join(5000)
                controller.finish(request); f.clean()
            }
        }
    }

    @Test fun exactLayoutAadAndMaterialAreAuthenticated() {
        val context = context(); val id = ByteArray(16) { it.toByte() }; val iv = ByteArray(12) { 4 }
        val header = BiometricSlot.header(id, context, iv)
        assertEquals(92, header.size)
        assertArrayEquals("PQBIOSLT".toByteArray(), header.copyOfRange(0, 8))
        assertEquals(112, ByteBuffer.wrap(header, 88, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertArrayEquals("pqvault/biometric-slot/v1\u0000".toByteArray() + header, BiometricSlot.aad(header))
        val encoded = header + ByteArray(112)
        assertEquals(204, BiometricSlot.parse(encoded).encode().size)
        BiometricSlot.validateMaterial(material(context), context)
        rejected { BiometricSlot.validateMaterial(material(context), ByteArray(48)) }
        rejected { BiometricSlot.validateMaterial(material(context).copyOf(97), context) }
    }
    @Test fun boundedReaderRejectsTruncationExtraBytesUnknownIdsAndLengths() {
        val encoded = BiometricSlot.header(ByteArray(16), context(), ByteArray(12)) + ByteArray(112)
        for (size in listOf(0, 203, 205, 10000)) rejected {
            BiometricSlot.read(ByteArrayInputStream(encoded.copyOf(size)))
        }
        for (at in listOf(0, 8, 10, 88, 91)) {
            val damaged = encoded.copyOf(); damaged[at] = (damaged[at].toInt() xor 8).toByte()
            rejected { BiometricSlot.parse(damaged) }
        }
        rejected { BiometricSlotStorage.locator("x".repeat(8193)) }
    }
    @Test fun freshMasterProofPrecedesKeyGenerationAndErrorWipesPassword() {
        val f = Fixture()
        try {
            f.native.failMaster = true
            val password = byteArrayOf(9); val request = f.begin(password)
            rejected { f.controller.prepareEnrollment(request, 3, f.context) }
            f.controller.finish(request)
            assertEquals(0, f.keys.creates); assertArrayEquals(byteArrayOf(0), password)
            assertNull(f.storage.read("content://vault/1"))
        } finally { f.clean() }
    }
    @Test fun missingOrDifferentCipherCannotPublishOrReachNative() {
        val f = Fixture()
        try {
            val slot = f.enroll()
            for (returned in listOf(null, Cipher.getInstance("AES/GCM/NoPadding"))) {
                val request = f.begin(); f.controller.prepareUnlock(request, f.context)
                rejected { f.controller.completeUnlock(request, returned) }
                f.controller.finish(request)
            }
            assertEquals(0, f.native.opens)
            assertArrayEquals(slot.encode(), f.storage.read("content://vault/1")!!.encode())
        } finally { f.clean() }
    }
    @Test fun cancelledEnrollmentWipesPendingMaterialAndCannotReplaceCompletedSlot() {
        val f = Fixture()
        try {
            val original = f.enroll().encode()
            // The native fixture returns a new secret buffer on this second enrollment.
            val native = Native(material(f.context))
            val controller = BiometricUnlock(f.storage, f.keys, native, java.util.concurrent.Executor { it.run() })
            val request = controller.begin("content://vault/1", byteArrayOf(9)) { true }
            val cipher = controller.prepareEnrollment(request, 3, f.context)
            controller.cancel()
            assertTrue(native.material.all { it == 0.toByte() })
            rejected { controller.completeEnrollment(request, cipher) }
            assertArrayEquals(original, f.storage.read("content://vault/1")!!.encode())
            assertEquals(1, f.keys.deleted.size)
        } finally { f.clean() }
    }
    @Test fun providerAndNativeReturningAfterCancellationCannotGenerateKeyOrAdmitHandle() {
        val f = Fixture()
        try {
            val password = byteArrayOf(9); val request = f.begin(password)
            f.controller.cancel() // Simulates file provider returning after lock/background/rotation.
            rejected { f.controller.prepareEnrollment(request, 3, f.context) }
            assertEquals(0, f.native.enrolls); assertEquals(0, f.keys.creates)
            val next = f.begin(byteArrayOf(9)); f.native.onEnroll = { f.controller.cancel() }
            rejected { f.controller.prepareEnrollment(next, 3, f.context) }
            assertTrue(f.bytes.all { it == 0.toByte() }); assertEquals(0, f.keys.creates)
        } finally { f.clean() }
    }
    @Test fun decryptedMaterialIsWipedAndStaleNativeHandleIsClosed() {
        val f = Fixture()
        try {
            f.enroll()
            val request = f.begin(); val cipher = f.controller.prepareUnlock(request, f.context)
            f.native.onOpen = { f.current = false }
            rejected { f.controller.completeUnlock(request, cipher) }
            assertEquals(listOf(7L), f.native.closed)
            assertFalse(f.controller.accept(request) { fail("Stale session admitted") })
        } finally { f.clean() }
    }
    @Test fun requestReplacementWipesOriginalPasswordAndRejectsLateCipher() {
        val f = Fixture()
        try {
            val password = byteArrayOf(4); val previous = f.begin(password)
            val next = f.begin(byteArrayOf(5))
            assertArrayEquals(byteArrayOf(0), password)
            rejected { f.controller.prepareEnrollment(previous, 3, f.context) }
            f.controller.finish(previous)
            assertTrue(f.controller.accept(next) {})
            f.controller.cancel()
        } finally { f.clean() }
    }
    @Test fun headerTamperContextMismatchAndReplacementAesKeyCannotDecrypt() {
        val f = Fixture()
        try {
            val slot = f.enroll()
            val id = BiometricSlot.keyHex(slot.keyId)
            val originalKey = f.keys.keys.getValue(id)
            val tampered = slot.encode(); tampered[28] = (tampered[28].toInt() xor 1).toByte()
            f.storage.commit("content://vault/1", f.storage.stage("content://vault/1", tampered))
            val request = f.begin()
            rejected { f.controller.prepareUnlock(request, f.context) }
            f.controller.finish(request)
            val altered = slot.encode(); altered[12] = (altered[12].toInt() xor 1).toByte()
            f.keys.keys[BiometricSlot.keyHex(altered.copyOfRange(12, 28))] = originalKey
            f.storage.commit("content://vault/1", f.storage.stage("content://vault/1", altered))
            val aadRequest = f.begin(); val cipher = f.controller.prepareUnlock(aadRequest, f.context)
            rejected { f.controller.completeUnlock(aadRequest, cipher) }; f.controller.finish(aadRequest)
            f.storage.commit("content://vault/1", f.storage.stage("content://vault/1", slot.encode()))
            f.keys.keys[id] = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val replacement = f.begin(); val wrong = f.controller.prepareUnlock(replacement, f.context)
            rejected { f.controller.completeUnlock(replacement, wrong) }; f.controller.finish(replacement)
            assertEquals(0, f.native.opens)
        } finally { f.clean() }
    }

    @Test fun cancellationDuringEncryptedStagingCannotPublishAndRemovesOnlyNewKeyAndStaging() {
        val f = Fixture()
        try {
            val original = f.enroll().encode()
            lateinit var controller: BiometricUnlock
            val storage = object : BiometricSlots by f.storage {
                override fun stage(id: String, encrypted: ByteArray): java.io.File {
                    val staging = f.storage.stage(id, encrypted)
                    assertEquals(204, staging.length().toInt())
                    controller.cancel() // Lock after fsync, before atomic commit.
                    return staging
                }
                override fun commit(id: String, staging: java.io.File) { fail("Stale encrypted slot was published") }
            }
            val native = Native(material(f.context))
            controller = BiometricUnlock(storage, f.keys, native, java.util.concurrent.Executor { it.run() })
            val request = controller.begin("content://vault/1", byteArrayOf(2)) { true }
            val cipher = controller.prepareEnrollment(request, 3, f.context)
            rejected { controller.completeEnrollment(request, cipher) }
            assertArrayEquals(original, f.storage.read("content://vault/1")!!.encode())
            assertTrue(native.material.all { it == 0.toByte() })
            assertEquals(1, f.keys.deleted.size)
            assertEquals(1, f.dir.listFiles()!!.size) // Only the previous completed slot remains.
        } finally { f.clean() }
    }

    @Test fun realDecryptCallsNativeOnlyOnceAndSuccessfulAdmissionStillRequiresCurrentRequest() {
        val f = Fixture()
        try {
            f.enroll()
            val request = f.begin(); val cipher = f.controller.prepareUnlock(request, f.context)
            assertEquals(7L, f.controller.completeUnlock(request, cipher))
            assertEquals(1, f.native.opens)
            var admitted = false
            assertTrue(f.controller.accept(request) { admitted = true })
            assertTrue(admitted)
            rejected { f.controller.completeUnlock(request, cipher) }
            assertEquals(1, f.native.opens)
            f.controller.finish(request)
            assertFalse(f.controller.accept(request) { fail("Finished request admitted") })
        } finally { f.clean() }
    }

    @Test fun sourceEpochAndForegroundInvalidationEachRejectLateCallbackAndWipePendingMaterial() {
        for (boundary in listOf("source", "epoch", "background", "manual-lock", "rotation")) {
            val f = Fixture()
            try {
                val leases = NativeSessionLease()
                val epoch = leases.epoch(); assertTrue(leases.register(3, epoch))
                val expected = VaultLocation("content://vault/1", "Test.pqv")
                var source = expected; var foreground = true
                val request = f.controller.begin(expected.id, byteArrayOf(2)) {
                    leases.epoch() == epoch && leases.current() == 3L && source === expected && foreground
                }
                val cipher = f.controller.prepareEnrollment(request, 3, f.context)
                when (boundary) {
                    "source" -> source = VaultLocation("content://vault/2", "Other.pqv")
                    "epoch" -> leases.invalidatePending()
                    "background" -> { foreground = false; f.controller.cancel() }
                    "manual-lock" -> { f.controller.cancel(); leases.lock() }
                    "rotation" -> f.controller.cancel()
                }
                rejected { f.controller.completeEnrollment(request, cipher) }
                f.controller.finish(request)
                assertTrue("Pending material retained after $boundary", f.bytes.all { it == 0.toByte() })
                assertNull(f.storage.read("content://vault/1"))
                assertEquals(1, f.keys.deleted.size)
                assertEquals(0, f.native.opens)
            } finally { f.clean() }
        }
    }

    @Test fun actualJniMasterProofEncryptedSlotAndNativeReopenConsumeOriginalMaterialArrays() {
        val directory = Files.createTempDirectory("pqvault-biometric-jni-").toFile()
        val slots = BiometricSlotStorage(directory); val keys = Keys()
        val master = "biometric-controller-test-only"
        var handle = NativeBridge.create(master.toByteArray())
        var reopened = 0L
        var exported: ByteArray? = null; var decrypted: ByteArray? = null
        val native = object : BiometricNative {
            override fun enroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray =
                NativeBridge.biometricEnroll(handle, data, password).also { exported = it }
            override fun unlock(data: ByteArray, material: ByteArray): Long {
                decrypted = material
                return NativeBridge.biometricUnlock(data, material)
            }
            override fun close(handle: Long) = NativeBridge.close(handle)
        }
        val controller = BiometricUnlock(slots, keys, native)
        try {
            val data = NativeBridge.save(handle)
            val wrong = byteArrayOf(9); val rejectedRequest = controller.begin("jni-fixture", wrong) { true }
            rejected { controller.prepareEnrollment(rejectedRequest, handle, data) }
            controller.finish(rejectedRequest)
            assertArrayEquals(byteArrayOf(0), wrong); assertEquals(0, keys.creates)
            val password = master.toByteArray(); val enrollment = controller.begin("jni-fixture", password) { true }
            val encrypt = controller.prepareEnrollment(enrollment, handle, data)
            assertTrue(password.all { it == 0.toByte() }); assertEquals(96, exported!!.size)
            assertTrue(controller.completeEnrollment(enrollment, encrypt)); controller.finish(enrollment)
            assertTrue(exported!!.all { it == 0.toByte() })
            NativeBridge.close(handle); handle = 0
            val request = controller.begin("jni-fixture") { true }
            val cipher = controller.prepareUnlock(request, data)
            reopened = controller.completeUnlock(request, cipher)
            assertTrue(reopened > 0)
            assertTrue(NativeBridge.snapshot(reopened).contains("categories"))
            assertTrue(decrypted!!.all { it == 0.toByte() })
            controller.finish(request)
        } finally {
            controller.cancel()
            if (handle > 0) NativeBridge.close(handle)
            if (reopened > 0) NativeBridge.close(reopened)
            directory.deleteRecursively()
        }
    }

    @Test fun blockingKeyCreationCannotDelayCancellationOrPendingMaterialWipe() {
        val f = Fixture()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1); val deleted = CountDownLatch(1)
        val keys = object : BiometricKeys by f.keys {
            override fun create(): BiometricEncryption {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
                return f.keys.create()
            }
            override fun delete(id: ByteArray) { f.keys.delete(id); deleted.countDown() }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1", byteArrayOf(7)) { true }
        val failure = AtomicReference<Throwable?>()
        val worker = thread(isDaemon = true) {
            try { controller.prepareEnrollment(request, 3, f.context) } catch (error: Throwable) { failure.set(error) }
        }
        var canceller: Thread? = null
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
            assertTrue("Cancellation waited for blocking Keystore creation", cancelled.await(1, TimeUnit.SECONDS))
            assertTrue("Pending material survived cancellation", f.bytes.all { it == 0.toByte() })
            release.countDown(); worker.join(5000)
            assertFalse(worker.isAlive); assertNotNull("Late key result was accepted", failure.get())
            assertTrue("Late-created key was orphaned", deleted.await(5, TimeUnit.SECONDS))
            assertNull(f.storage.read("content://vault/1"))
        } finally {
            release.countDown(); worker.join(5000); canceller?.join(5000)
            controller.finish(request); f.clean()
        }
    }

    @Test fun staleKeyCreationReturnCannotInstallCipherOrRetainNewAlias() {
        val f = Fixture()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val deleted = CountDownLatch(1)
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val keys = object : BiometricKeys by f.keys {
            override fun create(): BiometricEncryption {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
                return f.keys.create()
            }
            override fun delete(id: ByteArray) { f.keys.delete(id); deleted.countDown() }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1", byteArrayOf(7)) { current.get() }
        val failure = AtomicReference<Throwable?>()
        val worker = thread(isDaemon = true) {
            try { controller.prepareEnrollment(request, 3, f.context) } catch (error: Throwable) { failure.set(error) }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            current.set(false); release.countDown(); worker.join(5000)
            assertFalse(worker.isAlive)
            assertNotNull("Stale key result installed a cipher", failure.get())
            assertTrue("Stale new alias was not deleted", deleted.await(5, TimeUnit.SECONDS))
            assertTrue(f.bytes.all { it == 0.toByte() })
            assertNull(f.storage.read("content://vault/1"))
        } finally { release.countDown(); worker.join(5000); controller.finish(request); f.clean() }
    }

    @Test fun blockingAliasDeletionIsDetachedFromCancellationAndRequestInvalidation() {
        val f = Fixture()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1); val deleted = CountDownLatch(1)
        val keys = object : BiometricKeys by f.keys {
            override fun delete(id: ByteArray) {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
                f.keys.delete(id); deleted.countDown()
            }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1", byteArrayOf(7)) { true }
        var canceller: Thread? = null
        try {
            controller.prepareEnrollment(request, 3, f.context)
            canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue("Cancellation waited for blocking alias deletion", cancelled.await(1, TimeUnit.SECONDS))
            assertTrue(f.bytes.all { it == 0.toByte() })
            assertFalse(controller.accept(request) { fail("Cancelled request admitted") })
            release.countDown(); assertTrue(deleted.await(5, TimeUnit.SECONDS))
        } finally { release.countDown(); canceller?.join(5000); controller.finish(request); f.clean() }
    }

    @Test fun blockingExistingKeyLookupCannotDelayCancellationOrAcceptLateCipher() {
        val f = Fixture(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val keys = object : BiometricKeys by f.keys {
            override fun decrypt(slot: BiometricSlot): Cipher {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
                return f.keys.decrypt(slot)
            }
        }
        f.enroll()
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1") { true }
        val failure = AtomicReference<Throwable?>()
        val worker = thread(isDaemon = true) {
            try { controller.prepareUnlock(request, f.context) } catch (error: Throwable) { failure.set(error) }
        }
        var canceller: Thread? = null
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
            assertTrue("Cancellation waited for existing-key lookup", cancelled.await(1, TimeUnit.SECONDS))
            release.countDown(); worker.join(5000)
            assertFalse(worker.isAlive); assertNotNull(failure.get())
            assertEquals(0, f.native.opens)
            assertEquals(0, f.keys.deleted.size) // Existing slot key retained.
        } finally { release.countDown(); worker.join(5000); canceller?.join(5000); controller.finish(request); f.clean() }
    }

    @Test fun stalledEncryptionDoFinalCannotDelayWipeOrPublishReturnedCiphertext() {
        val f = Fixture(); lateinit var spi: PausingSpi
        val keys = object : BiometricKeys by f.keys {
            override fun create(): BiometricEncryption {
                val encryption = f.keys.create()
                spi = PausingSpi(encryption.cipher)
                return BiometricEncryption(encryption.keyId, PausingCipher(spi, Cipher.ENCRYPT_MODE))
            }
        }
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1", byteArrayOf(7)) { true }
        val cipher = controller.prepareEnrollment(request, 3, f.context)
        val failure = AtomicReference<Throwable?>(); val cancelled = CountDownLatch(1)
        val worker = thread(isDaemon = true) {
            try { controller.completeEnrollment(request, cipher) } catch (error: Throwable) { failure.set(error) }
        }
        var canceller: Thread? = null
        try {
            assertTrue(spi.entered.await(5, TimeUnit.SECONDS))
            canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
            assertTrue("Cancellation waited for encryption doFinal", cancelled.await(1, TimeUnit.SECONDS))
            assertTrue(f.bytes.all { it == 0.toByte() })
            spi.release.countDown(); worker.join(5000)
            assertFalse(worker.isAlive); assertNotNull(failure.get())
            assertNull(f.storage.read("content://vault/1"))
        } finally { spi.release.countDown(); worker.join(5000); canceller?.join(5000); controller.finish(request); f.clean() }
    }

    @Test fun plaintextReturningFromStalledDecryptAfterCancellationIsWipedBeforeNativeUse() {
        val f = Fixture(); lateinit var spi: PausingSpi
        val keys = object : BiometricKeys by f.keys {
            override fun decrypt(slot: BiometricSlot): Cipher {
                spi = PausingSpi(f.keys.decrypt(slot))
                return PausingCipher(spi, Cipher.DECRYPT_MODE)
            }
        }
        f.enroll()
        val controller = BiometricUnlock(f.storage, keys, f.native)
        val request = controller.begin("content://vault/1") { true }
        val cipher = controller.prepareUnlock(request, f.context)
        val failure = AtomicReference<Throwable?>(); val cancelled = CountDownLatch(1)
        val worker = thread(isDaemon = true) {
            try { controller.completeUnlock(request, cipher) } catch (error: Throwable) { failure.set(error) }
        }
        var canceller: Thread? = null
        try {
            assertTrue(spi.entered.await(5, TimeUnit.SECONDS))
            assertTrue(spi.output.get()!!.any { it != 0.toByte() })
            canceller = thread(isDaemon = true) { controller.cancel(); cancelled.countDown() }
            assertTrue("Cancellation waited for decrypt doFinal", cancelled.await(1, TimeUnit.SECONDS))
            spi.release.countDown(); worker.join(5000)
            assertFalse(worker.isAlive); assertNotNull(failure.get())
            assertTrue("Returned original plaintext was retained", spi.output.get()!!.all { it == 0.toByte() })
            assertEquals(0, f.native.opens); assertEquals(0, f.keys.deleted.size)
        } finally { spi.release.countDown(); worker.join(5000); canceller?.join(5000); controller.finish(request); f.clean() }
    }
}
