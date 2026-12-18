package org.pqvault.app

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PqcVaultUiTest {
    @get:Rule val compose = createComposeRule()
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int) = PackageManager.PERMISSION_GRANTED
    }
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    private fun await(vm: VaultViewModel, predicate: (VaultUiState) -> Boolean) =
        runBlocking { withTimeout(60_000) { vm.ui.first(predicate) } }

    @Test fun mainCreationRequiresRepeatedMasterAndSavesOnlyV2() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "pqc-ui-${System.nanoTime()}").apply { mkdirs() }
        val app = FixtureApplication(context, directory)
        val vm = VaultViewModel(app)
        val owner = Any()
        val uri = Uri.parse("content://org.pqvault.app.test.backup/pqc-create-${System.nanoTime()}")
        try {
            main { vm.onForeground(owner); vm.selectDocument(uri, true) }
            await(vm) { !it.busy && it.screen == Screen.Unlock }
            compose.setContent {
                val state by vm.ui.collectAsState()
                MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
            }
            compose.onNodeWithText("Постквантове шифрування даних").assertExists()
            compose.onNodeWithTag("biometric-unlock").assertDoesNotExist()
            compose.onNodeWithTag("pqc-master-password").performTextInput("synthetic-device-master")
            compose.onNodeWithText("Підготувати ключ").performScrollTo().performClick()
            await(vm) { !it.busy && it.pqcKeysPendingVerification }
            compose.onNodeWithTag("pqc-master-password").performTextInput("synthetic-device-master")
            compose.onNodeWithText("Перевірити ключ і створити базу").performScrollTo().performClick()
            await(vm) { it.screen == Screen.Entries }
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            assertEquals(2, bytes[8].toInt())
            assertEquals(320, PqcKeyStorage(File(app.noBackupFilesDir, "pqc")).read(bytes.copyOfRange(80, 144)).size)
            main { vm.lock(); vm.unlock("synthetic-device-master".toByteArray()) }
            await(vm) { it.screen == Screen.Entries }
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }

    @Test fun copyNeedsMatchingLocalPackageAndCorrectMaster() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "pqc-copy-${System.nanoTime()}").apply { mkdirs() }
        val app = FixtureApplication(context, directory)
        val handle = PqcTestVaultNative.create("synthetic-copy-master".toByteArray())
        val bytes = try { NativeBridge.save(handle) } finally { NativeBridge.close(handle) }
        File(directory, "vault.pqv").writeBytes(bytes)
        val vm = VaultViewModel(app)
        try {
            main { vm.selectLegacy(); vm.unlock("synthetic-copy-master".toByteArray()) }
            await(vm) { !it.busy && it.error != null }
            assertEquals(Screen.Unlock, vm.ui.value.screen)
            PqcTestVaultNative.installPackage(File(app.noBackupFilesDir, "pqc"), bytes)
            val wrong = "wrong-master".toByteArray()
            main { vm.unlock(wrong) }
            await(vm) { !it.busy && it.error != null }
            assertTrue(wrong.all { it == 0.toByte() })
            main { vm.unlock("synthetic-copy-master".toByteArray()) }
            await(vm) { it.screen == Screen.Entries }
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }
}
