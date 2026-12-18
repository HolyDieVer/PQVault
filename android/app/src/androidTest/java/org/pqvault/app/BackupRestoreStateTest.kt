package org.pqvault.app

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class BackupRestoreStateTest {
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
            if (uri.authority == "org.pqvault.app.test.backup") PackageManager.PERMISSION_GRANTED
            else super.checkUriPermission(uri, pid, uid, modeFlags)
    }
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    private fun awaitState(vm: VaultViewModel, condition: (VaultUiState) -> Boolean): VaultUiState =
        runBlocking { withTimeout(30_000) { vm.ui.first(condition) } }
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun directory() = File(context.cacheDir, "backup-state-${System.nanoTime()}").apply { mkdirs() }
    private fun original(directory: File): ByteArray {
        val native = PqcTestVaultNative.create("original-test-only".toByteArray())
        try {
            NativeBridge.upsert(native, """{"id":"55555555-5555-4555-8555-555555555555","title":"Original synthetic","username":"","password":"test-only","url":"","notes":"","category":null,"created_at":1,"modified_at":1}""")
            return NativeBridge.save(native).also { PqcTestVaultNative.writeFixture(directory, it) }
        } finally { NativeBridge.close(native) }
    }
    private fun unlockOriginal(vm: VaultViewModel) {
        main { vm.selectLegacy(); vm.unlock("original-test-only".toByteArray()) }
        awaitState(vm) { it.screen == Screen.Entries && !it.busy }
    }

    @Test fun wrongPasswordDamagedFileAndProviderFailureLeaveOriginalAvailable() {
        val directory = directory()
        val before = original(directory)
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), PqcTestVaultNative.readOnlyBytes)
        val vm = VaultViewModel(FixtureApplication(context, directory))
        try {
            unlockOriginal(vm)
            val good = Uri.parse("content://org.pqvault.app.test.readonly/vault")
            main { vm.selectDocument(good, false) }
            awaitState(vm) { !it.busy && it.canReturnToCurrent }
            val wrong = "wrong-test-only".toByteArray()
            main { vm.unlock(wrong) }
            awaitState(vm) { !it.busy && it.error != null }
            assertTrue(vm.ui.value.canReturnToCurrent)
            assertTrue(wrong.all { it == 0.toByte() })
            main { vm.returnToCurrent(); vm.unlock("original-test-only".toByteArray()) }
            assertEquals("Original synthetic", awaitState(vm) { it.screen == Screen.Entries }.entries.single().title)
            val corrupt = Uri.parse("content://org.pqvault.app.test.backup/corrupt-${System.nanoTime()}")
            main { vm.selectDocument(corrupt, false) }
            awaitState(vm) { !it.busy && it.canReturnToCurrent }
            main { vm.unlock("legacy-test-only".toByteArray()) }
            awaitState(vm) { !it.busy && it.error != null }
            assertTrue(vm.ui.value.canReturnToCurrent)
            main { vm.returnToCurrent() }
            val denied = Uri.parse("content://org.pqvault.app.test.backup/denied-${System.nanoTime()}")
            main { vm.selectDocument(denied, false) }
            awaitState(vm) { !it.busy && it.error != null }
            assertEquals("База у внутрішньому сховищі", vm.ui.value.fileName)
            main { vm.unlock("original-test-only".toByteArray()) }
            assertEquals("Original synthetic", awaitState(vm) { it.screen == Screen.Entries }.entries.single().title)
            assertArrayEquals(before, File(directory, "vault.pqv").readBytes())
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }

    @Test fun verifiedCandidateCommitsOnlyAfterAuthenticationAndNeverRewritesTheOriginal() {
        val directory = directory()
        val before = original(directory)
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), PqcTestVaultNative.readOnlyBytes)
        val vm = VaultViewModel(FixtureApplication(context, directory))
        try {
            unlockOriginal(vm)
            main { vm.selectDocument(Uri.parse("content://org.pqvault.app.test.readonly/vault"), false) }
            awaitState(vm) { !it.busy && it.canReturnToCurrent }
            main { vm.unlock("legacy-test-only".toByteArray()) }
            val verified = awaitState(vm) { it.screen == Screen.Entries }
            assertEquals("Synthetic account", verified.entries.single().title)
            assertFalse(verified.canReturnToCurrent)
            main { vm.lock() }
            assertEquals("Synthetic-read-only.pqv", vm.ui.value.fileName)
            main { vm.selectLegacy() }
            assertTrue(vm.ui.value.canReturnToCurrent)
            main { vm.unlock("wrong-test-only".toByteArray()) }
            awaitState(vm) { !it.busy && it.error != null }
            main { vm.returnToCurrent() }
            assertEquals("Synthetic-read-only.pqv", vm.ui.value.fileName)
            assertArrayEquals(before, File(directory, "vault.pqv").readBytes())
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }

    @Test fun lateNativeSaveCannotWriteTheFileOrRestoreStateAfterLock() {
        val directory = directory()
        val before = original(directory)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = AtomicReference<ByteArray>()
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), PqcTestVaultNative.readOnlyBytes)
        val vm = VaultViewModel(FixtureApplication(context, directory), persistenceNative = VaultPersistenceNative {
            val bytes = NativeBridge.save(it)
            returned.set(bytes); entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            bytes
        })
        try {
            unlockOriginal(vm)
            main { vm.saveEntry(null, EntryDraft("Late synthetic", "", "", "", null, "key"), "late-test-only".toByteArray()) }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            main { vm.lock() }
            release.countDown()
            runBlocking { withTimeout(10_000) { while (returned.get().any { it != 0.toByte() }) delay(10) } }
            assertEquals(Screen.Unlock, vm.ui.value.screen)
            assertArrayEquals(before, File(directory, "vault.pqv").readBytes())
        } finally { release.countDown(); main { vm.lock() }; directory.deleteRecursively() }
    }

    @Test fun pendingRecoveryExportsAfterBackgroundLockAndReopensOnAnIndependentSession() {
        val directory = directory()
        val before = original(directory)
        val app = FixtureApplication(context, directory)
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), PqcTestVaultNative.readOnlyBytes)
        val vm = VaultViewModel(app)
        val owner = Any()
        try {
            unlockOriginal(vm)
            val documents = AndroidDocumentIo(app)
            val source = documents.legacyLocation()!!
            val recovery = VaultFileStorage(documents, File(directory, "vault-recovery"))
            recovery.open(source)
            val changed = before.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            File(directory, "vault.pqv").writeBytes(changed)
            assertThrows(Exception::class.java) { recovery.save(source, before) }
            main { vm.lock(); vm.onBackground(owner); vm.onForeground(owner) }
            assertTrue(vm.ui.value.hasRecovery)
            val denied = Uri.parse("content://org.pqvault.app.test.backup/denied-${System.nanoTime()}")
            main { vm.exportRecovery(denied) }
            awaitState(vm) { !it.busy && it.error != null }
            assertTrue(recovery.hasRecovery(source))
            val target = Uri.parse("content://org.pqvault.app.test.backup/export-${System.nanoTime()}")
            main { vm.exportRecovery(target) }
            awaitState(vm) { !it.busy && it.notice != null }
            val bytes = context.contentResolver.openInputStream(target)!!.use { it.readBytes() }
            val independent = PqcTestVaultNative.unlock(bytes, "original-test-only".toByteArray())
            try { assertTrue(NativeBridge.snapshot(independent).contains("Original synthetic")) }
            finally { NativeBridge.close(independent) }
            assertTrue(vm.ui.value.canReturnToCurrent)
            main { vm.returnToCurrent() }
            assertEquals("База у внутрішньому сховищі", vm.ui.value.fileName)
            assertArrayEquals(changed, File(directory, "vault.pqv").readBytes())
            assertTrue(recovery.hasRecovery(source))
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }
}
