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
import java.util.concurrent.Executor
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
    private lateinit var slots: BiometricSlotStorage
    private val owner = Any()
    private val keys = Keys()
    private val prompt = Prompt()
    private var available = true

    private class Keys : BiometricKeys {
        private val values = mutableMapOf<String, SecretKey>()
        var next = 0
        var failCreate = false
        override fun create(): BiometricEncryption {
            check(!failCreate) { "Synthetic provider failure" }
            val id = ByteArray(16) { (++next).toByte() }
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            values[BiometricSlot.keyHex(id)] = key
            return BiometricEncryption(id, Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) })
        }
        override fun decrypt(slot: BiometricSlot): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, values.getValue(BiometricSlot.keyHex(slot.keyId)), GCMParameterSpec(128, slot.iv))
        }
        override fun delete(id: ByteArray) {
            values.remove(BiometricSlot.keyHex(id))
        }
    }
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
        slots = BiometricSlotStorage(File(application.noBackupFilesDir, "biometric"))
        vm = VaultViewModel(application, ioDispatcher = dispatcher,
            biometricFactory = { BiometricUnlock(BiometricSlotStorage(it), keys, JniBiometricNative, Executor { task -> task.run() }) },
            biometricAvailability = { available })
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
        val handle = NativeBridge.create(password())
        try { File(directory, "vault.pqv").writeBytes(NativeBridge.save(handle)) }
        finally { NativeBridge.close(handle) }
        vm.selectLegacy(); vm.unlock(password()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
        assertFalse(vm.ui.value.busy)
    }
    private fun enroll() {
        vm.openBiometricSettings()
        assertTrue(vm.ui.value.biometricSettingsOpen)
        val password = password()
        vm.enrollBiometric(password); scheduler.runCurrent()
        assertTrue(password.all { it == 0.toByte() })
        assertTrue(vm.ui.value.busy)
        assertTrue(prompt.current!!())
        prompt.succeed(); scheduler.runCurrent()
        assertFalse(vm.ui.value.busy)
        assertTrue(vm.ui.value.biometricEnabled)
        assertNotNull(slots.read("pqvault:legacy"))
    }

    @Test fun enrollmentUnlockAndDisableUseTheOriginalCipherAndRetainPasswordRecovery() {
        open(); enroll()
        vm.lock(); scheduler.runCurrent()
        assertTrue(vm.ui.value.canBiometricUnlock)
        vm.unlockBiometric(); scheduler.runCurrent()
        prompt.succeed(); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
        assertTrue(vm.ui.value.canBiometricUnlock)
        assertNull(vm.ui.value.error)
        vm.disableBiometric(); scheduler.runCurrent()
        assertFalse(vm.ui.value.biometricEnabled)
        assertNull(slots.read("pqvault:legacy"))
        vm.lock(); vm.unlock(password()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
    }

    @Test fun wrongMasterAndProviderFailureNeverPublishABiometricSlot() {
        open()
        vm.enrollBiometric("wrong-synthetic-master".toByteArray()); scheduler.runCurrent()
        assertFalse(vm.ui.value.busy)
        assertNotNull(vm.ui.value.error)
        assertNull(slots.read("pqvault:legacy"))
        keys.failCreate = true
        vm.enrollBiometric(password()); scheduler.runCurrent()
        assertNotNull(vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
        assertNull(slots.read("pqvault:legacy"))
    }

    @Test fun mismatchedCipherAndCancelledPromptNeverPublishOrUnlock() {
        open()
        vm.enrollBiometric(password()); scheduler.runCurrent()
        prompt.succeed(null); scheduler.runCurrent()
        assertNotNull(vm.ui.value.error)
        assertNull(slots.read("pqvault:legacy"))
        vm.enrollBiometric(password()); scheduler.runCurrent()
        prompt.error!!(BiometricFailure.prompt(5)); scheduler.runCurrent()
        assertFalse(vm.ui.value.busy)
        assertNull(vm.ui.value.error) // User cancellation is intentionally silent.
        enroll(); vm.lock(); scheduler.runCurrent()
        vm.unlockBiometric(); scheduler.runCurrent()
        prompt.succeed(null); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertNotNull(vm.ui.value.error)
    }

    @Test fun backgroundAndOwnerReplacementRejectLateCallbacksAndWipeMaster() {
        open()
        vm.enrollBiometric(password()); scheduler.runCurrent()
        val callback = prompt.result!!
        val cipher = prompt.cipher
        val current = prompt.current!!
        vm.onBackground(owner, immediately = true); scheduler.runCurrent()
        assertFalse(current())
        callback(cipher); scheduler.runCurrent()
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertFalse(vm.ui.value.biometricEnabled)
        val blocked = password()
        vm.enrollBiometric(blocked)
        assertTrue(blocked.all { it == 0.toByte() })
        vm.onForeground(owner); vm.unlock(password()); scheduler.runCurrent()
        vm.enrollBiometric(password()); scheduler.runCurrent()
        val late = prompt.result!!
        vm.attachBiometricPrompt(Any(), Prompt())
        late(prompt.cipher); scheduler.runCurrent()
        assertFalse(vm.ui.value.biometricEnabled)
        vm.detachBiometricPrompt(owner)
        assertTrue(prompt.cancellations > 0)
    }

    @Test fun lockedUnavailableBusyAndDetachedStatesRejectBiometricRequests() {
        vm.unlockBiometric(); vm.disableBiometric(); vm.openBiometricSettings()
        val locked = password(); vm.enrollBiometric(locked)
        assertTrue(locked.all { it == 0.toByte() })
        assertFalse(vm.ui.value.biometricSettingsOpen)
        open()
        available = false; vm.onForeground(owner); scheduler.runCurrent()
        val unavailable = password(); vm.enrollBiometric(unavailable)
        assertTrue(unavailable.all { it == 0.toByte() })
        available = true; vm.onForeground(owner); scheduler.runCurrent()
        vm.enrollBiometric(password())
        val busy = password(); vm.enrollBiometric(busy)
        assertTrue(busy.all { it == 0.toByte() })
        vm.disableBiometric(); vm.openBiometricSettings()
        scheduler.runCurrent()
        vm.detachBiometricPrompt(owner)
        val detached = password(); vm.enrollBiometric(detached)
        assertTrue(detached.all { it == 0.toByte() })
        assertFalse(vm.ui.value.busy)
    }

    @Test fun missingAndCorruptSlotsKeepThePasswordUnlockPathAvailable() {
        open(); vm.lock(); scheduler.runCurrent()
        vm.unlockBiometric(); scheduler.runCurrent()
        assertNotNull(vm.ui.value.error)
        vm.unlock(password()); scheduler.runCurrent(); enroll()
        val slot = slots.read("pqvault:legacy")!!.encode()
        slot[slot.lastIndex] = (slot.last().toInt() xor 1).toByte()
        slots.commit("pqvault:legacy", slots.stage("pqvault:legacy", slot))
        vm.lock(); scheduler.runCurrent(); vm.unlockBiometric(); scheduler.runCurrent()
        prompt.succeed(); scheduler.runCurrent()
        assertNotNull(vm.ui.value.error)
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        vm.unlock(password()); scheduler.runCurrent()
        assertEquals(Screen.Entries, vm.ui.value.screen)
    }

    @Test fun foregroundRefreshHandlesAnEpochChangeAndBackgroundDuringAvailabilityLookup() {
        vm.onForeground(owner)
        vm.selectLegacy()
        scheduler.runCurrent()
        assertTrue(vm.ui.value.biometricAvailable)
        available = false
        vm.onForeground(owner); vm.onBackground(owner); scheduler.runCurrent()
        assertTrue(vm.ui.value.biometricAvailable)
        vm.onForeground(owner); scheduler.runCurrent()
        assertFalse(vm.ui.value.biometricAvailable)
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
