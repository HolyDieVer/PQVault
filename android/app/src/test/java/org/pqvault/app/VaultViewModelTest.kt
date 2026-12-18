package org.pqvault.app

import android.app.Application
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(JniRobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class VaultViewModelTest {
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private lateinit var directory: File
    private lateinit var application: Application
    private lateinit var vm: VaultViewModel
    private val owner = Any()
    private val prompt = Prompt()

    private class Prompt : BiometricPromptAdapter {
        var cipher: Cipher? = null
        var current: (() -> Boolean)? = null
        var result: ((Cipher?) -> Unit)? = null
        var error: ((BiometricFailure) -> Unit)? = null
        var cancellations = 0
        override fun authenticate(cipher: Cipher, enrolling: Boolean, isCurrent: () -> Boolean,
            onResult: (Cipher?) -> Unit, onError: (BiometricFailure) -> Unit) {
            this.cipher = cipher; current = isCurrent; result = onResult; error = onError
        }
        override fun cancel() { cancellations++ }
        fun succeed(returned: Cipher? = cipher) { result!!(returned) }
    }

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        directory = Files.createTempDirectory("pqvault-viewmodel-test-").toFile()
        application = object : Application() {
            init { attachBaseContext(RuntimeEnvironment.getApplication()) }
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        }
        application.getSharedPreferences("appearance", 0).edit().clear().commit()
        vm = VaultViewModel(application, ioDispatcher = dispatcher,
            biometricFactory = { error("Old biometric factory must not run") },
            biometricAvailability = { true })
        vm.attachBiometricPrompt(owner, prompt)
        vm.onForeground(owner)
        scheduler.runCurrent()
    }
    @After fun cleanup() {
        vm.lock()
        scheduler.runCurrent()
        Dispatchers.resetMain()
        directory.deleteRecursively()
    }
    private fun password() = "viewmodel-synthetic-master".toByteArray()
    private fun open() {
        val handle = PqcTestVaultNative.create(password())
        try {
            val bytes = NativeBridge.save(handle)
            PqcTestVaultNative.installPackage(File(application.noBackupFilesDir, "pqc"), bytes)
            File(directory, "vault.pqv").writeBytes(bytes)
        }
        finally { NativeBridge.close(handle) }
        vm.selectLegacy(); vm.unlock(password()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
    }
    @Test fun biometricActionsRemainUnavailableEvenWithAStrongDeviceAndOldSlots() {
        open()
        val input = password()
        vm.openBiometricSettings(); vm.enrollBiometric(input); vm.unlockBiometric(); vm.disableBiometric()
        scheduler.runCurrent()
        assertTrue(input.all { it == 0.toByte() })
        assertFalse(vm.ui.value.biometricAvailable)
        assertFalse(vm.ui.value.biometricSettingsOpen)
        assertFalse(vm.ui.value.biometricEnabled)
        assertNull(prompt.result)
        vm.lock(); vm.unlockBiometric(); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        vm.unlock(password()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
    }

    @Test fun entryAndGroupMutationsPersistAndGeneratorSecretsAreWipedOnLock() {
        open()
        vm.editGroup(); vm.saveGroup(null, "Synthetic group", "folder"); scheduler.runCurrent()
        val group = vm.ui.value.categories.values.single()
        vm.openEntries(EntryFilter.Group(group.id)); vm.navigate(Screen.Edit)
        val input = "entry-synthetic-secret".toByteArray()
        vm.saveEntry(null, EntryDraft(" Synthetic entry ", "user", "https://example.com", "notes", group.id, "key"), input)
        scheduler.runCurrent()
        assertTrue(input.all { it == 0.toByte() })
        val entry = vm.ui.value.entries.single()
        assertEquals("Synthetic entry", entry.title)
        vm.navigate(Screen.Detail, entry.id); vm.reveal(entry.id); scheduler.runCurrent()
        val revealed = vm.ui.value.revealed!!
        assertEquals("entry-synthetic-secret", revealed.toString(Charsets.UTF_8))
        vm.hideSecret(); assertTrue(revealed.all { it == 0.toByte() })
        vm.navigate(Screen.Edit, entry.id); vm.openGenerator(); vm.generatePassword(); scheduler.runCurrent()
        assertNotNull(vm.ui.value.generated)
        vm.useGeneratedPassword { it.fill(0) }
        assertFalse(vm.ui.value.generatorOpen)
        vm.saveEntry(entry, EntryDraft("Updated", "", "", "", null, "key"), byteArrayOf()); scheduler.runCurrent()
        assertEquals("Updated", vm.ui.value.entries.single().title)
        vm.deleteEntry(entry.id); scheduler.runCurrent()
        assertTrue(vm.ui.value.entries.isEmpty())
        vm.setTheme(true); vm.setTheme(false); vm.setTheme(null)
        vm.setAutoLockSeconds(2); assertEquals(2, vm.ui.value.autoLockSeconds)
        vm.setAutoLockSeconds(-1); assertEquals(2, vm.ui.value.autoLockSeconds)
        vm.onBackground(owner)
        android.os.SystemClock.sleep(2000)
        scheduler.advanceTimeBy(2000); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
    }
}
