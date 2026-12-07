package org.pqvault.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files

class VaultFileStorageTest {
    @get:Rule val temp = TemporaryFolder()

    private class DiskDocuments : DocumentIo {
        var failNextWrite = false
        var failId: String? = null
        var failReadId: String? = null
        var externalAfterWrite: ByteArray? = null
        var afterWrite: (() -> Unit)? = null
        override fun read(id: String): InputStream {
            if (id == failReadId) throw IOException("Synthetic offline provider")
            return File(id).inputStream()
        }
        override fun write(id: String, bytes: ByteArray) {
            if (failNextWrite || failId == id) {
                failNextWrite = false
                File(id).writeBytes(bytes.take(3).toByteArray())
                throw IOException("Synthetic interrupted write")
            }
            File(id).writeBytes(bytes)
            externalAfterWrite?.let { update -> externalAfterWrite = null; File(id).writeBytes(update) }
            afterWrite?.let { callback -> afterWrite = null; callback() }
        }
    }

    private fun sample(value: Int) = byteArrayOf(80, 81, 86, 65, 85, 76, 84, 0, value.toByte())
    private fun location(file: File, writable: Boolean = true) = VaultLocation(file.path, file.name, writable)

    @Test fun creationAndEditsWriteOnlyTheSelectedFile() {
        val selected = temp.newFile("selected.pqv")
        val unrelated = temp.newFile("unrelated.pqv").apply { writeBytes(sample(9)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        storage.create(location(selected), sample(1))
        storage.save(location(selected), sample(2))
        assertArrayEquals(sample(2), selected.readBytes())
        assertArrayEquals(sample(9), unrelated.readBytes())
        assertFalse(storage.hasRecovery(location(selected)))
    }

    @Test fun openingDoesNotModifyAnExistingFile() {
        val file = temp.newFile("existing.pqv").apply { writeBytes(sample(3)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        assertArrayEquals(sample(3), storage.open(location(file)))
        assertArrayEquals(sample(3), file.readBytes())
    }

    @Test fun failedCleanupReportsTheSavedVaultAndRetainsPendingRecovery() {
        val file = temp.newFile("cleanup-failure.pqv").apply { writeBytes(sample(1)) }
        val recovery = temp.newFolder("cleanup-recovery")
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, recovery)
        storage.open(location(file))
        io.afterWrite = {
            val previous = requireNotNull(recovery.listFiles()).single { it.name.endsWith(".previous.pqv") }
            Files.delete(previous.toPath())
            check(previous.mkdir())
            File(previous, "blocked").writeText("synthetic cleanup blocker")
        }
        val error = assertThrows(IOException::class.java) { storage.save(location(file), sample(2)) }
        assertEquals("Vault saved; encrypted recovery cleanup failed", error.message)
        assertArrayEquals(sample(2), file.readBytes())
        assertTrue(storage.hasRecovery(location(file)))
        val destination = temp.newFile("cleanup-recovered.pqv")
        storage.exportRecovery(location(file), location(destination))
        assertArrayEquals(sample(2), destination.readBytes())
    }

    @Test fun cleanupToleratesRecoveryCopiesAlreadyRemoved() {
        val file = temp.newFile("already-cleaned.pqv").apply { writeBytes(sample(1)) }
        val recovery = temp.newFolder("already-cleaned-recovery")
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, recovery)
        storage.open(location(file))
        io.afterWrite = { requireNotNull(recovery.listFiles()).forEach { Files.delete(it.toPath()) } }
        storage.save(location(file), sample(2))
        assertArrayEquals(sample(2), file.readBytes())
        assertFalse(storage.hasRecovery(location(file)))
    }

    @Test fun createNeverOverwritesANonemptyTarget() {
        val file = temp.newFile("existing.pqv").apply { writeBytes(sample(4)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        assertThrows(Exception::class.java) { storage.create(location(file), sample(5)) }
        assertArrayEquals(sample(4), file.readBytes())
    }

    @Test fun anExternalChangeIsNotOverwritten() {
        val file = temp.newFile("shared.pqv").apply { writeBytes(sample(1)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        storage.open(location(file))
        file.writeBytes(sample(7))
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertArrayEquals(sample(7), file.readBytes())
        assertTrue(storage.hasRecovery(location(file)))
        val destination = temp.newFile("conflict-copy.pqv")
        storage.exportRecovery(location(file), location(destination))
        assertArrayEquals(sample(2), destination.readBytes())
    }

    @Test fun failedBiometricEnrollmentReadNeverRebasesTheLiveSessionOnAnExternalReplacement() {
        val file = temp.newFile("biometric-substitution.pqv").apply { writeBytes(sample(1)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("biometric-recovery"))
        val source = location(file)
        storage.open(source)
        assertArrayEquals(sample(1), storage.readForBiometricEnrollment(source))
        file.writeBytes(sample(7))
        assertThrows(Exception::class.java) { storage.readForBiometricEnrollment(source) }
        assertThrows(Exception::class.java) { storage.save(source, sample(2)) }
        assertArrayEquals(sample(7), file.readBytes())
        assertTrue(storage.hasRecovery(source))
        val destination = location(temp.newFile("biometric-recovery-copy.pqv"))
        storage.exportRecovery(source, destination)
        assertArrayEquals(sample(2), File(destination.id).readBytes())
    }

    @Test fun interruptedWritesRetainPendingEncryptedChangesForExplicitRecovery() {
        val file = temp.newFile("original.pqv").apply { writeBytes(sample(1)) }
        val destination = temp.newFile("recovered.pqv")
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        storage.open(location(file))
        io.failNextWrite = true
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertArrayEquals(sample(2).take(3).toByteArray(), file.readBytes())
        assertTrue(storage.hasRecovery(location(file)))
        storage.exportRecovery(location(file), location(destination))
        assertArrayEquals(sample(2), destination.readBytes())
    }

    @Test fun offlineProvidersDoNotDiscardLocalEncryptedChanges() {
        val file = temp.newFile("offline.pqv").apply { writeBytes(sample(1)) }
        val destination = temp.newFile("offline-recovered.pqv")
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        storage.open(location(file)); io.failReadId = file.path
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertArrayEquals(sample(1), file.readBytes())
        assertTrue(storage.hasRecovery(location(file)))
        storage.exportRecovery(location(file), location(destination))
        assertArrayEquals(sample(2), destination.readBytes())
    }

    @Test fun verificationMismatchNeverRollsBackAnotherWritersUpdate() {
        val file = temp.newFile("concurrent.pqv").apply { writeBytes(sample(1)) }
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        storage.open(location(file)); io.externalAfterWrite = sample(9)
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertArrayEquals(sample(9), file.readBytes())
        assertTrue(storage.hasRecovery(location(file)))
    }

    @Test fun readOnlyDocumentsCanBeOpenedButCannotBeSaved() {
        val file = temp.newFile("readonly.pqv").apply { writeBytes(sample(1)) }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        val source = location(file, writable = false)
        assertArrayEquals(sample(1), storage.open(source))
        assertThrows(Exception::class.java) { storage.save(source, sample(2)) }
        assertArrayEquals(sample(1), file.readBytes())
    }

    @Test fun invalidOrOversizedFilesAreRejectedBeforeNativeDecryption() {
        val file = temp.newFile("bad.pqv").apply { writeText("not a vault") }
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        assertThrows(Exception::class.java) { storage.open(location(file)) }
        file.writeBytes(ByteArray(16 * 1024 * 1024 + 145).also { sample(1).copyInto(it) })
        assertThrows(Exception::class.java) { storage.open(location(file)) }
    }

    @Test fun recoverySurvivesRestartEvenWhenTheProviderCannotRollback() {
        val file = temp.newFile("broken-provider.pqv").apply { writeBytes(sample(1)) }
        val recovery = temp.newFolder("recovery")
        val io = DiskDocuments().apply { failId = file.path }
        val storage = VaultFileStorage(io, recovery)
        storage.open(location(file))
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertFalse(sample(1).contentEquals(file.readBytes()))
        val restarted = VaultFileStorage(io, recovery)
        val destination = temp.newFile("recovered-after-restart.pqv")
        assertTrue(restarted.hasRecovery(location(file)))
        restarted.exportRecovery(location(file), location(destination))
        assertArrayEquals(sample(2), destination.readBytes())
    }

    @Test fun recoveryExportNeverOverwritesAnExistingDatabase() {
        val file = temp.newFile("source.pqv").apply { writeBytes(sample(1)) }
        val destination = temp.newFile("other.pqv").apply { writeBytes(sample(9)) }
        val io = DiskDocuments()
        val storage = VaultFileStorage(io, temp.newFolder("recovery"))
        storage.open(location(file)); io.failNextWrite = true
        assertThrows(Exception::class.java) { storage.save(location(file), sample(2)) }
        assertThrows(Exception::class.java) { storage.exportRecovery(location(file), location(destination)) }
        assertArrayEquals(sample(9), destination.readBytes())
    }

    @Test fun aRealNativeEncryptedVaultRoundtripsThroughTheChosenDocument() {
        val selected = location(temp.newFile("native.pqv"))
        val storage = VaultFileStorage(DiskDocuments(), temp.newFolder("recovery"))
        val handle = NativeBridge.create("document-test-only-master".toByteArray())
        var reopened = 0L
        try {
            storage.create(selected, NativeBridge.save(handle))
            NativeBridge.upsert(handle, "{\"id\":\"66666666-6666-4666-8666-666666666666\",\"title\":\"File fixture\",\"username\":\"synthetic\",\"password\":\"test-only-entry\",\"url\":\"\",\"notes\":\"\",\"category\":null,\"created_at\":1,\"modified_at\":1}")
            storage.save(selected, NativeBridge.save(handle))
            assertFalse(File(selected.id).readBytes().toString(Charsets.UTF_8).contains("test-only-entry"))
            val bytes = storage.open(selected)
            assertThrows(IllegalStateException::class.java) { NativeBridge.unlock(bytes, "wrong".toByteArray()) }
            reopened = NativeBridge.unlock(bytes, "document-test-only-master".toByteArray())
            assertTrue(NativeBridge.snapshot(reopened).contains("File fixture"))
        } finally { NativeBridge.close(handle); if (reopened > 0) NativeBridge.close(reopened) }
    }
}
