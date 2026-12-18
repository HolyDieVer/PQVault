package org.pqvault.app

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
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
class ReadOnlyUiTest {
    @get:Rule val compose = createComposeRule()
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
            if (modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) PackageManager.PERMISSION_DENIED
            else super.checkUriPermission(uri, pid, uid, modeFlags)
    }
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    @Test fun realReadOnlyDocumentAllowsHiddenCopyAndRejectsEntryAndGroupChanges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "readonly-ui-${System.nanoTime()}").apply { mkdirs() }
        val uri = Uri.parse("content://org.pqvault.app.test.readonly/vault")
        val beforeFile = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        PqcTestVaultNative.installPackage(File(directory, "no-backup/pqc"), beforeFile)
        val vm = VaultViewModel(FixtureApplication(context, directory))
        try {
            main { vm.selectDocument(uri, create = false); vm.setForeground(true) }
            runBlocking { withTimeout(30_000) { vm.ui.first { !it.busy && it.screen == Screen.Unlock } } }
            assertTrue(vm.ui.value.readOnly)
            main { vm.unlock("legacy-test-only".toByteArray()) }
            runBlocking { withTimeout(30_000) { vm.ui.first { it.screen == Screen.Entries } } }
            val entry = vm.ui.value.entries.single()
            val beforeEntries = vm.ui.value.entries
            val beforeGroups = vm.ui.value.categories
            main { vm.navigate(Screen.Detail, entry.id) }
            compose.setContent {
                val state by vm.ui.collectAsState()
                MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
            }
            var previousOwner: String? = null
            main { previousOwner = context.getSystemService(ClipboardManager::class.java).primaryClipDescription?.extras
                ?.getString(AndroidPasswordClipboard.OWNER_MARKER) }
            compose.onNodeWithContentDescription("Скопіювати пароль").assertIsEnabled()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
            compose.waitUntil(10_000) {
                val marker = context.getSystemService(ClipboardManager::class.java).primaryClipDescription?.extras
                    ?.getString(AndroidPasswordClipboard.OWNER_MARKER)
                marker != null && marker != previousOwner
            }
            main {
                assertEquals("fixture password", context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
                assertNull(vm.ui.value.revealed)
            }
            compose.onNodeWithText("Редагувати").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText("Видалити").assertIsNotEnabled()
            val password = "synthetic-rejected-change".toByteArray()
            main {
                vm.saveEntry(entry, EntryDraft("Rejected", "", "", "", null, "steam"), password)
                vm.saveGroup(entry.category, "Rejected", "steam")
                vm.navigate(Screen.Edit, entry.id)
            }
            assertArrayEquals(ByteArray(password.size), password)
            assertEquals(Screen.Detail, vm.ui.value.screen)
            assertEquals(beforeEntries, vm.ui.value.entries)
            assertEquals(beforeGroups, vm.ui.value.categories)
            main { vm.openEntries(EntryFilter.Group(requireNotNull(entry.category))) }
            compose.onNodeWithContentDescription("Редагувати групу").assertIsNotEnabled()
            compose.onNodeWithText("Додати запис").assertIsNotEnabled()
            compose.onNodeWithText("Додати групу").assertIsNotEnabled()
            main { vm.editGroup(entry.category) }
            assertEquals(Screen.Entries, vm.ui.value.screen)
            assertArrayEquals(beforeFile, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        } finally { main { vm.setForeground(false); vm.lock() }; directory.deleteRecursively() }
    }
}
