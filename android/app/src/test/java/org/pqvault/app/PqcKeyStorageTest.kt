package org.pqvault.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class PqcKeyStorageTest {
    @get:Rule val temp = TemporaryFolder()
    private val fingerprints = ByteArray(64) { it.toByte() }
    private fun encrypted(value: Int = 1) = ByteArray(320) { value.toByte() }.apply {
        "PQKEYB01".toByteArray().copyInto(this)
    }
    private fun name() = fingerprints.joinToString("") { "%02x".format(it.toInt() and 255) } + ".pqkeys"

    @Test fun persistsOnlyVerifiedEncryptedPackage() {
        val directory = temp.newFolder("pqc")
        val storage = PqcKeyStorage(directory)
        val packageBytes = encrypted()
        storage.createVerified(fingerprints, packageBytes) { it.contentEquals(packageBytes) }
        assertArrayEquals(packageBytes, storage.read(fingerprints))
        assertEquals(listOf(name()), directory.listFiles()!!.map { it.name })
        assertThrows(Exception::class.java) { storage.createVerified(fingerprints, encrypted(2)) { true } }
        assertArrayEquals(packageBytes, storage.read(fingerprints))
    }

    @Test fun nonemptyTargetIsNeverReplacedOrVerified() {
        val directory = temp.newFolder("pqc")
        val target = File(directory, name()).apply { writeBytes(encrypted(9)) }
        var verified = false
        assertThrows(Exception::class.java) {
            PqcKeyStorage(directory).createVerified(fingerprints, encrypted()) { verified = true; true }
        }
        assertFalse(verified)
        assertArrayEquals(encrypted(9), target.readBytes())
    }

    @Test fun packageAndFingerprintBoundsAndMagicAreRequiredBeforeVerification() {
        val directory = temp.newFolder("pqc")
        val storage = PqcKeyStorage(directory)
        for (size in listOf(319, 321)) {
            val bytes = ByteArray(size).apply { "PQKEYB01".toByteArray().copyInto(this) }
            assertThrows(Exception::class.java) { storage.createVerified(fingerprints, bytes) { fail("Must not verify invalid framing"); true } }
        }
        assertThrows(Exception::class.java) { storage.createVerified(fingerprints, ByteArray(320)) { true } }
        for (size in listOf(63, 65)) {
            assertThrows(Exception::class.java) { storage.createVerified(ByteArray(size), encrypted()) { true } }
            assertThrows(Exception::class.java) { storage.read(ByteArray(size)) }
        }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun failedOrThrowingVerificationLeavesNoReadyPackageOrStagingFile() {
        val directory = temp.newFolder("pqc")
        val storage = PqcKeyStorage(directory)
        assertThrows(Exception::class.java) { storage.createVerified(fingerprints, encrypted()) { false } }
        assertFalse(File(directory, name()).exists())
        assertThrows(Exception::class.java) { storage.read(fingerprints) }
        assertTrue(directory.listFiles()!!.isEmpty())
        assertThrows(IOException::class.java) { storage.createVerified(fingerprints, encrypted()) { throw IOException("Synthetic verification failure") } }
        assertTrue(directory.listFiles()!!.isEmpty())
        storage.createVerified(fingerprints, encrypted()) { true }
    }

    @Test fun verificationRunsOnExactReadBackBeforePublication() {
        val directory = temp.newFolder("pqc")
        val packageBytes = encrypted()
        PqcKeyStorage(directory).createVerified(fingerprints, packageBytes) { readBack ->
            assertArrayEquals(packageBytes, readBack)
            assertFalse(File(directory, name()).exists())
            val staged = directory.listFiles()!!.single()
            assertArrayEquals(packageBytes, staged.readBytes())
            true
        }
        assertArrayEquals(packageBytes, PqcKeyStorage(directory).read(fingerprints))
    }

    @Test fun changedStagedReadBackCannotBePublished() {
        val directory = temp.newFolder("pqc")
        val storage = PqcKeyStorage(directory)
        assertThrows(Exception::class.java) {
            storage.createVerified(fingerprints, encrypted()) {
                directory.listFiles()!!.single().writeBytes(encrypted(7))
                true
            }
        }
        assertFalse(File(directory, name()).exists())
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun readsAreBoundedAndReturnIndependentEncryptedCopies() {
        val directory = temp.newFolder("pqc")
        val storage = PqcKeyStorage(directory)
        val target = File(directory, name())
        for (size in listOf(319, 321, 1_000_000)) {
            target.writeBytes(ByteArray(size).apply { "PQKEYB01".toByteArray().copyInto(this) })
            assertThrows(Exception::class.java) { storage.read(fingerprints) }
        }
        target.writeBytes(ByteArray(320))
        assertThrows(Exception::class.java) { storage.read(fingerprints) }
        target.writeBytes(encrypted())
        storage.read(fingerprints).fill(0)
        assertArrayEquals(encrypted(), storage.read(fingerprints))
    }

    @Test fun concurrentInstancesCannotReplaceTheWinner() {
        val directory = temp.newFolder("pqc")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val successes = AtomicInteger()
        val failures = AtomicInteger()
        val unexpected = AtomicReference<Throwable?>()
        val first = thread {
            try {
                PqcKeyStorage(directory).createVerified(fingerprints, encrypted(1)) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    true
                }
                successes.incrementAndGet()
            } catch (error: Throwable) { unexpected.set(error) }
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val second = thread {
            started.countDown()
            try { PqcKeyStorage(directory).createVerified(fingerprints, encrypted(2)) { true }; successes.incrementAndGet() }
            catch (_: IOException) { failures.incrementAndGet() }
        }
        try { assertTrue(started.await(10, TimeUnit.SECONDS)) }
        finally { release.countDown(); first.join(10_000); second.join(10_000) }
        assertFalse(first.isAlive)
        assertFalse(second.isAlive)
        assertNull(unexpected.get())
        assertEquals(1, successes.get())
        assertEquals(1, failures.get())
        assertArrayEquals(encrypted(1), PqcKeyStorage(directory).read(fingerprints))
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test fun realNativeAuthenticationVerifiesTheSeparatelyStoredPackage() {
        val password = "pqc-storage-synthetic-master".toByteArray()
        try {
            val packageBytes = NativeBridge.pqcCreateKeys(password.copyOf())
            val initial = NativeBridge.pqcUnlockKeys(packageBytes, password.copyOf())
            val expected = try { NativeBridge.pqcKeyFingerprints(initial) } finally { NativeBridge.pqcCloseKeys(initial) }
            val directory = temp.newFolder("pqc")
            val storage = PqcKeyStorage(directory)
            storage.createVerified(expected, packageBytes) { readBack ->
                val fresh = NativeBridge.pqcUnlockKeys(readBack, password.copyOf())
                try { NativeBridge.pqcKeyFingerprints(fresh).contentEquals(expected) }
                finally { NativeBridge.pqcCloseKeys(fresh) }
            }
            val restored = NativeBridge.pqcUnlockKeys(storage.read(expected), password.copyOf())
            try { assertArrayEquals(expected, NativeBridge.pqcKeyFingerprints(restored)) }
            finally { NativeBridge.pqcCloseKeys(restored) }
            assertEquals(320L, directory.listFiles()!!.single().length())
        } finally { password.fill(0) }
    }
}
