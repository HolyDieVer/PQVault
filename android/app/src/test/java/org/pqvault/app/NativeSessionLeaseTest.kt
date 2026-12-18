package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class NativeSessionLeaseTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun backgroundLockImmediatelyWipesAPasswordWaitingForFileInput() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val password = "lease-test-only".toByteArray()
        val epoch = lease.beginPassword(password)
        assertEquals(0L, lease.lock())
        assertArrayEquals(ByteArray(password.size), password)
        assertNotEquals(epoch, lease.epoch())
    }

    @Test fun aNativeHandleReturningAfterLockCannotBeRegistered() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val epoch = lease.beginPassword("test-only".toByteArray())
        lease.lock()
        val native = PqcTestVaultNative.create("lease-test-only".toByteArray())
        try {
            assertFalse(lease.register(native, epoch))
            assertEquals(0L, lease.current())
        } finally { NativeBridge.close(native) }
    }

    @Test fun aRegisteredNativeVaultCanBeClosedBeforeDocumentIoCompletes() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val epoch = lease.beginPassword("test-only".toByteArray())
        val native = PqcTestVaultNative.create("lease-test-only".toByteArray())
        assertTrue(lease.register(native, epoch))
        val encrypted = NativeBridge.save(native)
        val selected = temp.newFile("blocked.pqv")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val io = object : DocumentIo {
            override fun read(id: String): InputStream = File(id).inputStream()
            override fun write(id: String, bytes: ByteArray) {
                entered.countDown(); release.await()
                File(id).writeBytes(bytes)
            }
        }
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        val worker = Thread {
            try { storage.create(VaultLocation(selected.path, selected.name), encrypted) }
            catch (error: Throwable) { failure.set(error) }
        }
        worker.start()
        try {
            assertTrue(entered.await(15, TimeUnit.SECONDS))
            assertEquals(native, lease.lock())
            NativeBridge.close(native)
            assertThrows(IllegalStateException::class.java) { NativeBridge.snapshot(native) }
            assertEquals(0L, lease.current())
            assertTrue(worker.isAlive)
        } finally {
            release.countDown(); worker.join(10_000)
            runCatching { NativeBridge.close(native) }
        }
        assertNull(failure.get())
    }

    @Test fun finishingAnOldRequestDoesNotClearANewerPassword() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val old = "old-test-only".toByteArray()
        val current = "current-test-only".toByteArray()
        lease.beginPassword(old); lease.lock(); lease.beginPassword(current)
        lease.finishPassword(old)
        assertArrayEquals("current-test-only".toByteArray(), current)
        lease.lock()
        assertArrayEquals(ByteArray(current.size), current)
    }
    @Test fun graceInvalidatesPendingSecretsAndLateResultsWhileKeepingRegisteredNativeSession() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val native = PqcTestVaultNative.create("grace-lease-test-master".toByteArray())
        try {
            val epoch = lease.epoch()
            assertTrue(lease.register(native, epoch))
            val pending = "pending-synthetic-input".toByteArray()
            lease.beginPassword(pending)
            val result = SecretBuffer()
            val request = result.begin()
            lease.invalidatePending()
            result.clear()
            assertEquals(native, lease.current())
            assertNotEquals(epoch, lease.epoch())
            assertArrayEquals(ByteArray(pending.size), pending)
            val late = "late-synthetic-result".toByteArray()
            assertFalse(result.complete(request, late))
            assertArrayEquals(ByteArray(late.size), late)
            assertTrue(NativeBridge.snapshot(native).contains("entries"))
            assertFalse(lease.register(native, epoch))
            assertEquals(native, lease.lock())
            assertEquals(0L, lease.current())
        } finally { NativeBridge.close(native) }
    }

    @Test fun pendingKeysAreClosedAndDetachedOnLockAndGraceInvalidation() {
        val closed = mutableListOf<Long>()
        val lease = NativeSessionLease { closed.add(it) }
        val password = "pending-key-test-only".toByteArray()
        var epoch = lease.beginPassword(password)
        assertTrue(lease.registerKey(11, epoch))
        assertEquals(0L, lease.lock())
        assertEquals(listOf(11L), closed)
        assertArrayEquals(ByteArray(password.size), password)
        assertFalse(lease.registerKey(12, epoch))
        assertEquals(listOf(11L, 12L), closed)
        epoch = lease.epoch()
        assertTrue(lease.registerKey(13, epoch))
        lease.invalidatePending()
        assertEquals(listOf(11L, 12L, 13L), closed)
        assertTrue(lease.registerKey(14, lease.epoch()))
        lease.lock()
        assertEquals(listOf(11L, 12L, 13L, 14L), closed)
        lease.lock()
        assertEquals(4, closed.size)
    }

    @Test fun registrationRequiresPositiveHandlesAndOnlyOnePendingKey() {
        val closed = mutableListOf<Long>()
        val lease = NativeSessionLease { closed.add(it) }
        val epoch = lease.epoch()
        assertFalse(lease.registerKey(0, epoch))
        assertFalse(lease.registerKey(-1, epoch))
        assertTrue(closed.isEmpty())
        assertTrue(lease.registerKey(21, epoch))
        assertFalse(lease.registerKey(22, epoch))
        assertEquals(listOf(22L), closed)
        assertFalse(lease.registerKey(21, epoch))
        assertEquals(listOf(22L), closed)
        assertFalse(lease.register(31, epoch))
        lease.clearKey(22)
        assertFalse(lease.register(31, epoch))
        lease.clearKey(21)
        assertTrue(lease.register(31, epoch))
        assertFalse(lease.registerKey(23, epoch))
        assertEquals(listOf(22L, 23L), closed)
        assertEquals(31L, lease.lock())
        assertEquals(listOf(22L, 23L), closed)
    }

    @Test fun aStaleDuplicateRegistrationDoesNotCloseTheOwnedPendingHandle() {
        val closed = mutableListOf<Long>()
        val lease = NativeSessionLease { closed.add(it) }
        assertTrue(lease.registerKey(41, lease.epoch()))
        assertFalse(lease.registerKey(41, lease.epoch() - 1))
        assertTrue(closed.isEmpty())
        lease.lock()
        assertEquals(listOf(41L), closed)
    }

    @Test fun pendingKeyCleanupRunsAfterStateClearAndOutsideTheLeaseGuard() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val lease = NativeSessionLease {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        assertTrue(lease.registerKey(51, lease.epoch()))
        val oldEpoch = lease.epoch()
        val worker = Thread { try { lease.invalidatePending() } catch (error: Throwable) { failure.set(error) } }
        worker.start()
        val probed = CountDownLatch(1)
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val probe = Thread {
                try {
                    assertNotEquals(oldEpoch, lease.epoch())
                    assertEquals(0L, lease.current())
                    assertTrue(lease.register(61, lease.epoch()))
                } catch (error: Throwable) { failure.set(error) }
                finally { probed.countDown() }
            }
            probe.start()
            assertTrue("Lease guard must be available while cleanup is blocked", probed.await(3, TimeUnit.SECONDS))
            probe.join(3_000)
        } finally { release.countDown(); worker.join(10_000) }
        assertFalse(worker.isAlive)
        assertNull(failure.get())
        assertEquals(61L, lease.lock())
    }

    @Test fun aRealNativeKeyReturningAfterLockIsClosedOnRejectedRegistration() {
        val password = "late-key-synthetic-master".toByteArray()
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val epoch = lease.beginPassword(password.copyOf())
        lease.lock()
        val encrypted = NativeBridge.pqcCreateKeys(password.copyOf())
        val key = NativeBridge.pqcUnlockKeys(encrypted, password.copyOf())
        try {
            assertFalse(lease.registerKey(key, epoch))
            assertThrows(IllegalStateException::class.java) { NativeBridge.pqcKeyFingerprints(key) }
        } finally { password.fill(0); runCatching { NativeBridge.pqcCloseKeys(key) } }
    }

    @Test fun aConsumedNativeKeyMustBeClearedBeforeItsVaultCanRegister() {
        val password = "key-transfer-synthetic-master".toByteArray()
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val encrypted = NativeBridge.pqcCreateKeys(password.copyOf())
        val key = NativeBridge.pqcUnlockKeys(encrypted, password.copyOf())
        var native = 0L
        try {
            val epoch = lease.epoch()
            assertTrue(lease.registerKey(key, epoch))
            native = NativeBridge.create(key)
            assertFalse(lease.register(native, epoch))
            lease.clearKey(key)
            assertTrue(lease.register(native, epoch))
            assertTrue(NativeBridge.snapshot(native).contains("entries"))
            assertEquals(native, lease.lock())
        } finally {
            password.fill(0)
            lease.clearKey(key)
            runCatching { NativeBridge.pqcCloseKeys(key) }
            if (native > 0) NativeBridge.close(native)
        }
    }
}
