package org.pqvault.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RestorePasswordUiTest {
    @get:Rule val compose = createComposeRule()
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
    }
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    @Test fun returningFromACandidateClearsUnsubmittedMasterInput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "restore-input-${System.nanoTime()}").apply { mkdirs() }
        val native = PqcTestVaultNative.create("original-test-only".toByteArray())
        try { PqcTestVaultNative.writeFixture(directory, NativeBridge.save(native)) }
        finally { NativeBridge.close(native) }
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), PqcTestVaultNative.readOnlyBytes)
        val vm = VaultViewModel(FixtureApplication(context, directory))
        try {
            main { vm.selectLegacy(); vm.unlock("original-test-only".toByteArray()) }
            runBlocking { withTimeout(30_000) { vm.ui.first { it.screen == Screen.Entries } } }
            main { vm.selectDocument(Uri.parse("content://org.pqvault.app.test.readonly/vault"), false) }
            runBlocking { withTimeout(30_000) { vm.ui.first { !it.busy && it.canReturnToCurrent } } }
            compose.setContent {
                val state by vm.ui.collectAsState()
                MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
            }
            compose.onNode(hasSetTextAction()).performTextInput("unsubmitted-test-only")
            assertTrue(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isNotEmpty())
            compose.onNodeWithText("Повернутися до поточної бази").performScrollTo().performClick()
            compose.onNodeWithText("База у внутрішньому сховищі").assertExists()
            assertEquals("", compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            compose.onNodeWithText("Розблокувати").assertIsNotEnabled()
        } finally { main { vm.lock() }; directory.deleteRecursively() }
    }
}
