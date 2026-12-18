package org.pqvault.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(JniRobolectricTestRunner::class)
@Config(sdk = [30])
class PqcVaultUiTest {
    class Provider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("New.pqv")) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
        companion object { lateinit var target: File; val modes = mutableListOf<String>() }
    }
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private lateinit var directory: File
    private lateinit var app: Application
    private lateinit var vm: VaultViewModel
    private val owner = Any()
    private fun master() = "synthetic-pqc-master".toByteArray()

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        directory = Files.createTempDirectory("pqc-viewmodel-").toFile()
        app = object : Application() {
            init { attachBaseContext(RuntimeEnvironment.getApplication()) }
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int) = PackageManager.PERMISSION_GRANTED
        }
        vm = VaultViewModel(app, ioDispatcher = dispatcher,
            biometricFactory = { null }, biometricAvailability = { true })
        vm.onForeground(owner)
        Provider.target = File(directory, "new.pqv").apply { writeBytes(byteArrayOf()) }
        Provider.modes.clear()
        ShadowContentResolver.registerProviderInternal("pqc.test", Robolectric.buildContentProvider(Provider::class.java).create().get())
        // Robolectric resolver suppliers give each read its own real bounded disk stream.
        val resolver = Shadows.shadowOf(app.contentResolver)
        val uri = Uri.parse("content://pqc.test/new")
        resolver.registerInputStreamSupplier(uri) { Provider.target.inputStream() }
        resolver.registerOutputStreamSupplier(uri) { Provider.target.outputStream() }
    }
    @After fun cleanup() {
        vm.lock(); scheduler.runCurrent(); Dispatchers.resetMain(); directory.deleteRecursively()
    }
    private fun fixture(withPackage: Boolean = true): ByteArray {
        val handle = PqcTestVaultNative.create(master())
        try {
            NativeBridge.upsert(handle, """{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic PQC","username":"","password":"synthetic-secret","url":"","notes":"","category":null,"created_at":1,"modified_at":1}""")
            val bytes = NativeBridge.save(handle)
            if (withPackage) {
                val fingerprints = PqcTestVaultNative.fingerprintsFor(bytes)
                val encrypted = PqcTestVaultNative.packageFor(fingerprints)
                PqcKeyStorage(File(app.noBackupFilesDir, "pqc")).createVerified(fingerprints, encrypted) { it.contentEquals(encrypted) }
            }
            File(directory, "vault.pqv").writeBytes(bytes)
            vm.selectLegacy()
            return bytes
        } finally { NativeBridge.close(handle) }
    }
    @Test fun wrongMasterKeepsTheVaultLockedAndWipesInput() {
        fixture()
        val wrong = "wrong-master".toByteArray()
        vm.unlock(wrong); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertNotNull(vm.ui.value.error)
        assertTrue(wrong.all { it == 0.toByte() })
    }
    @Test fun copiedVaultWithoutLocalPackageCannotOpen() {
        fixture(false)
        vm.unlock(master()); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertTrue(vm.ui.value.entries.isEmpty())
        assertNotNull(vm.ui.value.error)
    }
    @Test fun correctMasterAndMatchingPackageOpenV2WithoutBiometricFallback() {
        val bytes = fixture()
        assertEquals(2, bytes[8].toInt())
        vm.unlock(master()); scheduler.runCurrent()
        assertEquals("Synthetic PQC", vm.ui.value.entries.single().title)
        assertFalse(vm.ui.value.biometricAvailable)
        assertFalse(vm.ui.value.canBiometricUnlock)
    }
    @Test fun oldVersionIsRejectedWithoutOpeningOrChangingTheFile() {
        val bytes = fixture().apply { this[8] = 1 }
        File(directory, "vault.pqv").writeBytes(bytes)
        vm.unlock(master()); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertEquals("Цей формат файлу не підтримується.", vm.ui.value.error)
        assertArrayEquals(bytes, File(directory, "vault.pqv").readBytes())
    }
    @Test fun actualShortV1DevelopmentFileIsRejectedAsUnsupported() {
        val root = File(requireNotNull(System.getProperty("pqvault.projectRoot")))
        val bytes = root.resolve("tests/fixtures/legacy-icons-0.3.pqv").readBytes()
        File(directory, "vault.pqv").writeBytes(bytes)
        vm.selectLegacy(); vm.unlock(master()); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertEquals("Цей формат файлу не підтримується.", vm.ui.value.error)
        assertArrayEquals(bytes, File(directory, "vault.pqv").readBytes())
    }
    @Test fun lockBeforeQueuedAuthenticationWipesInputAndRejectsLateSuccess() {
        fixture()
        val input = master()
        vm.unlock(input); vm.lock(); scheduler.runCurrent()
        assertTrue(input.all { it == 0.toByte() })
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertTrue(vm.ui.value.entries.isEmpty())
        assertFalse(vm.ui.value.busy)
    }
    private fun newTarget() {
        vm.selectDocument(Uri.parse("content://pqc.test/new"), true); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.hasVault)
    }
    @Test fun creationRequiresFreshRepeatedMasterAndPersistsSeparateEncryptedKeys() {
        var created = false
        var savedBytes = 0
        vm = VaultViewModel(app, ioDispatcher = dispatcher,
            persistenceNative = VaultPersistenceNative { NativeBridge.save(it).also { data -> savedBytes = data.size } },
            pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun create(keyHandle: Long): Long = jniPqcVaultNative.create(keyHandle).also { created = true }
        })
        vm.onForeground(owner)
        newTarget()
        val first = master()
        vm.preparePqcKeys(first); scheduler.runCurrent()
        assertTrue(first.all { it == 0.toByte() })
        assertTrue(vm.ui.value.pqcKeysPendingVerification)
        assertFalse(vm.ui.value.pqcKeyReady)
        assertEquals(0, Provider.target.length())
        assertFalse(File(app.noBackupFilesDir, "pqc").exists())
        val wrong = "wrong-repeat".toByteArray()
        vm.verifyPqcKeys(wrong); scheduler.runCurrent()
        assertNotNull(vm.ui.value.error)
        assertTrue(wrong.all { it == 0.toByte() })
        assertEquals(0, Provider.target.length())
        val repeated = master()
        vm.verifyPqcKeys(repeated); scheduler.runCurrent()
        assertTrue(repeated.all { it == 0.toByte() })
        assertEquals("created=$created, save=$savedBytes, modes=${Provider.modes}, readOnly=${vm.ui.value.readOnly}, recovery=${vm.ui.value.hasRecovery}, length=${Provider.target.length()}, error=${vm.ui.value.error}", Screen.Entries, vm.ui.value.screen)
        assertTrue(vm.ui.value.pqcKeyReady)
        assertFalse(vm.ui.value.pqcKeysPendingVerification)
        val bytes = Provider.target.readBytes()
        assertEquals(2, bytes[8].toInt())
        val packageBytes = PqcKeyStorage(File(app.noBackupFilesDir, "pqc")).read(bytes.copyOfRange(80, 144))
        assertEquals(320, packageBytes.size)
        assertFalse(bytes.toString(Charsets.UTF_8).contains("PQKEYB01"))
        vm.lock(); vm.unlock(master()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
    }
    @Test fun lockDuringRealNativeKeyAuthenticationRejectsTheReturnedPositiveHandle() {
        fixture()
        var returned = 0L
        val adapter = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long {
                returned = jniPqcVaultNative.pqcUnlockKeys(data, password)
                vm.lock()
                return returned
            }
        }
        vm.lock(); scheduler.runCurrent()
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = adapter)
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(master()); scheduler.runCurrent()
        assertTrue(returned > 0)
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertTrue(vm.ui.value.entries.isEmpty())
        assertFalse(vm.ui.value.busy)
        assertThrows(IllegalStateException::class.java) { NativeBridge.pqcKeyFingerprints(returned) }
    }
    @Test fun backgroundDropsPendingCreationAndWipesQueuedRepeatedInput() {
        newTarget(); vm.preparePqcKeys(master()); scheduler.runCurrent()
        val repeated = master()
        vm.verifyPqcKeys(repeated); vm.onBackground(owner); scheduler.runCurrent()
        assertTrue(repeated.all { it == 0.toByte() })
        assertFalse(vm.ui.value.pqcKeysPendingVerification)
        assertFalse(vm.ui.value.pqcKeyReady)
        assertEquals(0, Provider.target.length())
        assertTrue(vm.ui.value.entries.isEmpty())
    }
    @Test fun clearingViewModelStillClosesAKeyReturnedAfterCancellation() {
        fixture()
        vm.lock(); scheduler.runCurrent()
        val store = ViewModelStore()
        var returned = 0L
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long {
                returned = jniPqcVaultNative.pqcUnlockKeys(data, password)
                store.clear()
                return returned
            }
        })
        store.put("pqc", vm)
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(master()); scheduler.runCurrent()
        assertTrue(returned > 0)
        assertTrue(vm.ui.value.entries.isEmpty())
        try { assertThrows(IllegalStateException::class.java) { NativeBridge.pqcKeyFingerprints(returned) } }
        finally { runCatching { NativeBridge.pqcCloseKeys(returned) } }
    }
    @Test fun unavailableNativeLibraryKeepsTheCandidateLockedAndWipesMaster() {
        fixture()
        vm.lock(); scheduler.runCurrent()
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long = throw UnsatisfiedLinkError("Synthetic unavailable library")
        })
        val password = master()
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(password); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
        assertNotNull(vm.ui.value.error)
        assertTrue(password.all { it == 0.toByte() })
    }
    @Test fun nonpositiveNativeKeyCannotLeaveTheUnlockBusyOrAuthorizeASession() {
        fixture()
        vm.lock(); scheduler.runCurrent()
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray) = 0L
        })
        val password = master()
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(password); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
        assertNotNull(vm.ui.value.error)
        assertTrue(password.all { it == 0.toByte() })
    }
    @Test fun nonpositiveNativeVaultReturnClosesItsStillOwnedKeyAndNeverWrites() {
        var returned = 0L
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long =
                jniPqcVaultNative.pqcUnlockKeys(data, password).also { returned = it }
            override fun create(keyHandle: Long) = 0L
        })
        vm.onForeground(owner); newTarget()
        vm.preparePqcKeys(master()); scheduler.runCurrent()
        vm.verifyPqcKeys(master()); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
        assertNotNull(vm.ui.value.error)
        assertEquals(0, Provider.target.length())
        try { assertThrows(IllegalStateException::class.java) { NativeBridge.pqcKeyFingerprints(returned) } }
        finally { runCatching { NativeBridge.pqcCloseKeys(returned) } }
    }
    @Test fun unavailableNativeSaveLocksAndPreservesTheExistingCiphertext() {
        val bytes = fixture()
        vm.lock(); scheduler.runCurrent()
        vm = VaultViewModel(app, ioDispatcher = dispatcher,
            persistenceNative = VaultPersistenceNative { throw UnsatisfiedLinkError("Synthetic unavailable save") })
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(master()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
        val input = "synthetic-entry-password".toByteArray()
        vm.saveEntry(null, EntryDraft("Synthetic failed save", "", "", "", null, "key"), input)
        scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
        assertNotNull(vm.ui.value.error)
        assertTrue(input.all { it == 0.toByte() })
        assertArrayEquals(bytes, File(directory, "vault.pqv").readBytes())
    }
    @Test fun mismatchedAuthenticatedLocalPackageCannotAuthorizeTheFile() {
        val bytes = fixture(false)
        val other = PqcTestVaultNative.create(master())
        val otherBytes = try { NativeBridge.save(other) } finally { NativeBridge.close(other) }
        val wrongPackage = PqcTestVaultNative.packageFor(PqcTestVaultNative.fingerprintsFor(otherBytes))
        PqcKeyStorage(File(app.noBackupFilesDir, "pqc")).createVerified(bytes.copyOfRange(80, 144), wrongPackage) { it.contentEquals(wrongPackage) }
        vm.lock(); scheduler.runCurrent()
        var returned = 0L
        var vaultAttempted = false
        vm = VaultViewModel(app, ioDispatcher = dispatcher, pqcNative = object : PqcVaultNative by jniPqcVaultNative {
            override fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long =
                jniPqcVaultNative.pqcUnlockKeys(data, password).also { returned = it }
            override fun unlock(data: ByteArray, keyHandle: Long): Long {
                vaultAttempted = true
                return jniPqcVaultNative.unlock(data, keyHandle)
            }
        })
        vm.onForeground(owner); vm.selectLegacy(); vm.unlock(master()); scheduler.runCurrent()
        assertTrue(returned > 0)
        assertFalse(vaultAttempted)
        assertNotNull(vm.ui.value.error)
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertThrows(IllegalStateException::class.java) { NativeBridge.pqcKeyFingerprints(returned) }
    }
}
