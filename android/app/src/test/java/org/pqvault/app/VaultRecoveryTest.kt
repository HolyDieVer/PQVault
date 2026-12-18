package org.pqvault.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

class VaultRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private class DiskIo : DocumentIo {
        var fail: String? = null
        var corrupt: String? = null
        override fun read(id: String): InputStream = File(id).inputStream()
        override fun write(id: String, bytes: ByteArray) {
            if (id == fail) { File(id).writeBytes(bytes.take(17).toByteArray()); throw IOException("fixture interruption") }
            File(id).writeBytes(if (id == corrupt) bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() } else bytes)
        }
    }
    private fun location(file: File, writable: Boolean = true) = VaultLocation(file.path, file.name, writable)
    private fun encrypted(title: String): ByteArray {
        val handle = PqcTestVaultNative.create("backup-test-only".toByteArray())
        try {
            NativeBridge.upsert(handle, """{"id":"11111111-1111-4111-8111-111111111111","title":"$title","username":"","password":"synthetic-secret","url":"","notes":"","category":null,"created_at":1,"modified_at":1}""")
            return NativeBridge.save(handle)
        } finally { NativeBridge.close(handle) }
    }
    private fun reopen(bytes: ByteArray): String {
        val handle = PqcTestVaultNative.unlock(bytes, "backup-test-only".toByteArray())
        try { return NativeBridge.snapshot(handle) } finally { NativeBridge.close(handle) }
    }

    @Test fun recoveryExportsPendingBytesEvenIfTheSourceLaterChanges() {
        val io = DiskIo()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        val original = temp.newFile("source.pqv")
        val first = encrypted("Captured")
        storage.create(location(original), encrypted("Original"))
        io.fail = original.path
        assertThrows(Exception::class.java) { storage.save(location(original), first) }
        io.fail = null
        val later = encrypted("Later")
        original.writeBytes(later)
        val target = temp.newFile("recovered.pqv")
        storage.exportRecovery(location(original), location(target))
        assertArrayEquals(later, original.readBytes())
        assertArrayEquals(first, target.readBytes())
        assertTrue(reopen(target.readBytes()).contains("Captured"))
        assertFalse(reopen(target.readBytes()).contains("Later"))
        assertThrows(Exception::class.java) { PqcTestVaultNative.unlock(target.readBytes(), "wrong-test-only".toByteArray()) }
        val damaged = target.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) { PqcTestVaultNative.unlock(damaged, "backup-test-only".toByteArray()) }
        assertArrayEquals(later, original.readBytes())
    }

    @Test fun failedRecoveryRetainsSourceAndPendingEditsAndCanBeRetriedElsewhere() {
        val io = DiskIo()
        val recovery = temp.newFolder("recovery")
        val storage = VaultFileStorage(io, recovery)
        val original = temp.newFile("source.pqv")
        val first = encrypted("Original")
        val pending = encrypted("Pending")
        storage.create(location(original), first)
        original.writeBytes(encrypted("External"))
        assertThrows(Exception::class.java) { storage.save(location(original), pending) }
        val baseline = original.readBytes()
        val broken = temp.newFile("broken.pqv")
        io.fail = broken.path
        assertThrows(Exception::class.java) { storage.exportRecovery(location(original), location(broken)) }
        assertArrayEquals(baseline, original.readBytes())
        assertTrue(storage.hasRecovery(location(original)))
        val target = temp.newFile("retry.pqv")
        storage.exportRecovery(location(original), location(target))
        assertTrue(reopen(target.readBytes()).contains("Pending"))
        assertTrue(storage.hasRecovery(location(original)))
        val recovered = temp.newFile("recovered.pqv")
        storage.exportRecovery(location(original), location(recovered))
        assertArrayEquals(pending, recovered.readBytes())
        for (file in recovery.listFiles().orEmpty()) {
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("synthetic-secret"))
        }
    }

    @Test fun recoveryNeverOverwritesSourceOrExistingOrReadOnlyTargetsAndVerifiesReadBack() {
        val io = DiskIo()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        val bytes = encrypted("Original")
        val original = temp.newFile("source.pqv").apply { writeBytes(bytes) }
        storage.open(location(original))
        val changed = encrypted("External")
        original.writeBytes(changed)
        assertThrows(Exception::class.java) { storage.save(location(original), bytes) }
        val existing = temp.newFile("existing.pqv").apply { writeBytes(bytes) }
        assertThrows(Exception::class.java) { storage.exportRecovery(location(original), location(original)) }
        assertThrows(Exception::class.java) { storage.exportRecovery(location(original), location(existing)) }
        val readOnly = temp.newFile("read-only.pqv")
        assertThrows(Exception::class.java) { storage.exportRecovery(location(original), location(readOnly, false)) }
        val corrupt = temp.newFile("corrupt.pqv")
        io.corrupt = corrupt.path
        assertThrows(Exception::class.java) { storage.exportRecovery(location(original), location(corrupt)) }
        assertArrayEquals(changed, original.readBytes())
        assertArrayEquals(bytes, existing.readBytes())
        assertEquals(0L, readOnly.length())
        assertTrue(storage.hasRecovery(location(corrupt)))
    }
    @Test fun cancelledProviderReadsCannotConfirmRecoveryAndRetainPendingBytes() {
        val bytes = encrypted("Pending recovery")
        val changed = encrypted("External source")
        val source = temp.newFile("cancel-source.pqv").apply { writeBytes(changed) }
        // First read checks empty target; third read verifies the completed write.
        for (blockedRead in listOf(1, 3)) {
            val target = temp.newFile("cancel-target-$blockedRead.pqv")
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val active = java.util.concurrent.atomic.AtomicBoolean(true)
            val reads = java.util.concurrent.atomic.AtomicInteger(0)
            val result = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val io = object : DocumentIo {
                override fun read(id: String): InputStream {
                    if (reads.incrementAndGet() == blockedRead) {
                        entered.countDown()
                        check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    return File(id).inputStream()
                }
                override fun write(id: String, bytes: ByteArray) { File(id).writeBytes(bytes) }
            }
            val directory = temp.newFolder("cancel-recovery-$blockedRead")
            val setup = VaultFileStorage(DiskIo(), directory)
            source.writeBytes(bytes)
            setup.open(location(source))
            source.writeBytes(changed)
            assertThrows(Exception::class.java) { setup.save(location(source), bytes) }
            val files = VaultFileStorage(io, directory)
            val worker = kotlin.concurrent.thread {
                try { files.exportRecovery(location(source), location(target)) { active.get() } }
                catch (error: Throwable) { result.set(error) }
            }
            try {
                assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                active.set(false); release.countDown(); worker.join(10_000)
                assertFalse(worker.isAlive)
                assertNotNull(result.get())
                assertArrayEquals(changed, source.readBytes())
                if (blockedRead == 1) assertEquals(0L, target.length())
                else {
                    assertArrayEquals(bytes, target.readBytes())
                    assertTrue(files.hasRecovery(location(target)))
                }
            } finally { release.countDown(); worker.join(10_000) }
        }
    }

}
