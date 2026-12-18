package org.pqvault.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class VaultSessionSaverTest {
    @get:Rule val temp = TemporaryFolder()
    private object DiskIo : DocumentIo {
        override fun read(id: String): InputStream = File(id).inputStream()
        override fun write(id: String, bytes: ByteArray) { File(id).writeBytes(bytes) }
    }

    @Test fun nativeSaveReturningAfterLockCannotWriteTheSource() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val handle = PqcTestVaultNative.create("saver-test-only".toByteArray())
        val epoch = lease.epoch()
        assertTrue(lease.register(handle, epoch))
        val baseline = NativeBridge.save(handle)
        val source = temp.newFile("source.pqv").apply { writeBytes(baseline) }
        val location = VaultLocation(source.path, source.name)
        val files = VaultFileStorage(DiskIo, temp.newFolder("recovery"))
        files.open(location)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = AtomicReference<Throwable?>()
        val returned = AtomicReference<ByteArray>()
        val saver = VaultSessionSaver(lease, VaultPersistenceNative {
            val bytes = NativeBridge.save(it)
            returned.set(bytes)
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            bytes
        })
        val worker = thread {
            try { saver.persist(handle, epoch, files, location) } catch (error: Throwable) { result.set(error) }
        }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            NativeBridge.close(lease.lock())
            release.countDown()
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertNotNull(result.get())
            assertArrayEquals(baseline, source.readBytes())
            assertFalse(files.hasRecovery(location))
            assertTrue(returned.get().all { it == 0.toByte() })
        } finally { release.countDown(); worker.join(10_000); runCatching { NativeBridge.close(handle) } }
    }

    @Test fun graceRejectsOldSaveButAFreshEpochCanStillPersist() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val handle = PqcTestVaultNative.create("grace-test-only".toByteArray())
        val epoch = lease.epoch()
        assertTrue(lease.register(handle, epoch))
        val saver = VaultSessionSaver(lease, VaultPersistenceNative {
            val bytes = NativeBridge.save(it)
            lease.invalidatePending()
            bytes
        })
        val baseline = NativeBridge.save(handle)
        val source = temp.newFile("grace-source.pqv").apply { writeBytes(baseline) }
        val location = VaultLocation(source.path, source.name)
        val files = VaultFileStorage(DiskIo, temp.newFolder("grace-recovery"))
        files.open(location)
        try {
            assertThrows(Exception::class.java) { saver.persist(handle, epoch, files, location) }
            assertEquals(handle, lease.current())
            assertArrayEquals(baseline, source.readBytes())
            VaultSessionSaver(lease, jniVaultPersistenceNative).persist(handle, lease.epoch(), files, location)
            val reopened = PqcTestVaultNative.unlock(source.readBytes(), "grace-test-only".toByteArray())
            NativeBridge.close(reopened)
        } finally { NativeBridge.close(lease.lock()) }
    }
    @Test fun lockWhileProviderReadsBaselinePreventsTheWriteAndRetainsEncryptedRecovery() {
        val lease = NativeSessionLease(NativeBridge::pqcCloseKeys)
        val handle = PqcTestVaultNative.create("provider-lock-test-only".toByteArray())
        val epoch = lease.epoch()
        assertTrue(lease.register(handle, epoch))
        val baseline = NativeBridge.save(handle)
        val source = temp.newFile("blocked-source.pqv").apply { writeBytes(baseline) }
        val location = VaultLocation(source.path, source.name)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val block = java.util.concurrent.atomic.AtomicBoolean(false)
        val io = object : DocumentIo {
            override fun read(id: String): InputStream {
                if (block.compareAndSet(true, false)) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                return File(id).inputStream()
            }
            override fun write(id: String, bytes: ByteArray) { File(id).writeBytes(bytes) }
        }
        val files = VaultFileStorage(io, temp.newFolder("blocked-recovery"))
        files.open(location)
        block.set(true)
        val saver = VaultSessionSaver(lease, jniVaultPersistenceNative)
        val result = AtomicReference<Throwable?>()
        val worker = thread {
            try { saver.persist(handle, epoch, files, location) } catch (error: Throwable) { result.set(error) }
        }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            NativeBridge.close(lease.lock())
            release.countDown(); worker.join(10_000)
            assertFalse(worker.isAlive)
            assertNotNull("Invalidated provider operation must fail", result.get())
            assertArrayEquals(baseline, source.readBytes())
            assertTrue(files.hasRecovery(location))
        } finally { release.countDown(); worker.join(10_000); runCatching { NativeBridge.close(handle) } }
    }

}
