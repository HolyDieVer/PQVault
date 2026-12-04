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
        val lease = NativeSessionLease()
        val password = "lease-test-only".toByteArray()
        val epoch = lease.beginPassword(password)
        assertEquals(0L, lease.lock())
        assertArrayEquals(ByteArray(password.size), password)
        assertNotEquals(epoch, lease.epoch())
    }

    @Test fun aNativeHandleReturningAfterLockCannotBeRegistered() {
        val lease = NativeSessionLease()
        val epoch = lease.beginPassword("test-only".toByteArray())
        lease.lock()
        val native = NativeBridge.create("lease-test-only".toByteArray())
        try {
            assertFalse(lease.register(native, epoch))
            assertEquals(0L, lease.current())
        } finally { NativeBridge.close(native) }
    }

    @Test fun aRegisteredNativeVaultCanBeClosedBeforeDocumentIoCompletes() {
        val lease = NativeSessionLease()
        val epoch = lease.beginPassword("test-only".toByteArray())
        val native = NativeBridge.create("lease-test-only".toByteArray())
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
        val lease = NativeSessionLease()
        val old = "old-test-only".toByteArray()
        val current = "current-test-only".toByteArray()
        lease.beginPassword(old); lease.lock(); lease.beginPassword(current)
        lease.finishPassword(old)
        assertArrayEquals("current-test-only".toByteArray(), current)
        lease.lock()
        assertArrayEquals(ByteArray(current.size), current)
    }
    @Test fun graceInvalidatesPendingSecretsAndLateResultsWhileKeepingRegisteredNativeSession() {
        val lease = NativeSessionLease()
        val native = NativeBridge.create("grace-lease-test-master".toByteArray())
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

}
