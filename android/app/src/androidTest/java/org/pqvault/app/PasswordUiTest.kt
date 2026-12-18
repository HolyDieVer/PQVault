package org.pqvault.app

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PasswordUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val id = "99999999-9999-4999-8999-999999999999"

    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir(): File = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
    }

    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private fun withVault(native: PasswordNative = JniPasswordNative, action: (VaultViewModel) -> Unit) {
        val directory = File(context.cacheDir, "password-ui-${System.nanoTime()}").apply { mkdirs() }
        val handle = PqcTestVaultNative.create("ui-tools-test-master".toByteArray())
        try {
            NativeBridge.upsert(handle, """{"id":"$id","title":"Synthetic tools","username":"","password":"hidden-ui-test-only","url":"","notes":"","category":null,"created_at":1,"modified_at":1}""")
            PqcTestVaultNative.writeFixture(directory, NativeBridge.save(handle))
        } finally { NativeBridge.close(handle) }
        val vm = VaultViewModel(FixtureApplication(context, directory), native)
        try {
            main { vm.selectLegacy(); vm.unlock("ui-tools-test-master".toByteArray()); vm.setForeground(true) }
            runBlocking { withTimeout(30_000) { vm.ui.first { it.screen == Screen.Entries } } }
            action(vm)
        } finally {
            main { vm.setForeground(false); vm.lock() }
            directory.deleteRecursively()
        }
    }

    @Test fun hiddenPasswordCanBeCopiedFromReadOnlyDetailWithoutReveal() = withVault { vm ->
        main { vm.navigate(Screen.Detail, id) }
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { DetailScreen(state.entries.single(), state.copy(readOnly = true), vm) }
        }
        compose.onNodeWithText("••••••••••••").assertIsDisplayed()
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
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!
            assertEquals("hidden-ui-test-only", clip.getItemAt(0).text.toString())
            assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            assertNull(vm.ui.value.revealed)
        }
        compose.onNodeWithText("••••••••••••").assertIsDisplayed()
    }

    @Test fun generatorUseUpdatesEditorWithoutSavingAndClosingWipesResult() = withVault { vm ->
        val before = vm.ui.value.entries
        main { vm.navigate(Screen.Edit) }
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { EditScreen(null, state, vm) }
        }
        compose.onNodeWithText("Генератор паролів").performClick()
        compose.onNodeWithText("Згенерувати").performClick()
        compose.waitUntil(10_000) { vm.ui.value.generated != null }
        val bytes = vm.ui.value.generated!!
        compose.onNodeWithText("Використати пароль").performScrollTo().performClick()
        compose.waitUntil(10_000) { !vm.ui.value.generatorOpen }
        assertTrue(bytes.all { it == 0.toByte() })
        assertNull(vm.ui.value.generated)
        assertEquals(before, vm.ui.value.entries)
        compose.onNodeWithTag("entry-password").assert(hasText("••••••••••••••••••••"))
    }

    @Test fun entryDraftSavesMetadataAndKeepsAnUnchangedPassword() = withVault { vm ->
        val original = vm.ui.value.entries.single()
        val draft = EntryDraft("  Updated synthetic  ", "synthetic user", "https://example.invalid", "synthetic notes", null, "steam")
        main { vm.navigate(Screen.Edit, id); vm.saveEntry(original, draft, ByteArray(0)) }
        val saved = runBlocking { withTimeout(30_000) { vm.ui.first { !it.busy && it.screen == Screen.Entries } } }.entries.single()
        assertEquals(original.id, saved.id)
        assertEquals("Updated synthetic", saved.title)
        assertEquals(draft.username, saved.username)
        assertEquals(draft.url, saved.url)
        assertEquals(draft.notes, saved.notes)
        assertEquals(draft.categoryId, saved.category)
        assertEquals(draft.iconId, saved.iconId)
        assertEquals(original.createdAt, saved.createdAt)
        main { vm.navigate(Screen.Detail, id); vm.reveal(id) }
        val revealed = runBlocking { withTimeout(10_000) { vm.ui.first { it.revealed != null } } }.revealed
        assertEquals("hidden-ui-test-only", revealed?.toString(Charsets.UTF_8))
        main { vm.hideSecret() }
        assertTrue(requireNotNull(revealed).all { it == 0.toByte() })
    }

    @Test fun lockDuringEntranceMotionRemovesSecretUiOnTheNextFrame() = withVault { vm ->
        main { vm.navigate(Screen.Detail, id); vm.reveal(id) }
        val bytes = requireNotNull(runBlocking { withTimeout(10_000) { vm.ui.first { it.revealed != null } } }.revealed)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
        }
        compose.mainClock.advanceTimeByFrame()
        main { vm.lock() }
        assertTrue(bytes.all { it == 0.toByte() })
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("hidden-ui-test-only").assertDoesNotExist()
        compose.onNodeWithText("Synthetic tools").assertDoesNotExist()
        compose.onNodeWithText("Майстер-пароль").assertExists()
    }

    @Test fun hideDuringEntranceMotionRemovesPlaintextOnTheNextFrame() = withVault { vm ->
        main { vm.navigate(Screen.Detail, id); vm.reveal(id) }
        val bytes = requireNotNull(runBlocking { withTimeout(10_000) { vm.ui.first { it.revealed != null } } }.revealed)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
        }
        compose.mainClock.advanceTimeByFrame()
        main { vm.hideSecret() }
        assertTrue(bytes.all { it == 0.toByte() })
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("hidden-ui-test-only").assertDoesNotExist()
        compose.onNodeWithText("••••••••••••").assertExists()
    }

    @Test fun changingThemeDuringMotionKeepsTheUnsubmittedEditorDraft() = withVault { vm ->
        var dark by mutableStateOf(false)
        val before = vm.ui.value.entries
        main { vm.navigate(Screen.Edit, id) }
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme(colorScheme = animatedVaultColorScheme(dark)) { VaultApp(state, vm, {}, {}, {}) }
        }
        compose.onNodeWithTag("entry-password").performTextInput("draft-only")
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { dark = true }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("entry-password").assert(hasText("••••••••••"))
        compose.mainClock.advanceTimeBy(240)
        compose.onNodeWithTag("entry-password").assert(hasText("••••••••••"))
        assertEquals(before, vm.ui.value.entries)
    }

    @Test fun generatorExplainsNoTypesAndLengthBelowEnabledTypeCount() = withVault { vm ->
        main { vm.navigate(Screen.Edit); vm.openGenerator() }
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { PasswordGeneratorDialog(state, vm) {} }
        }
        main { vm.setGeneratorOptions(GeneratorOptions(length = 1)) }
        compose.onNodeWithText("Згенерувати").assertIsNotEnabled()
        compose.onNodeWithText("Довжина має бути не меншою за кількість увімкнених типів (4).").assertExists()
        main { vm.setGeneratorOptions(GeneratorOptions(1, false, false, false, false)) }
        compose.onNodeWithText("Увімкніть хоча б один тип символів.").assertExists()
        compose.onNodeWithText("Згенерувати").assertIsNotEnabled()
        main { vm.setGeneratorOptions(GeneratorOptions(1, true, false, false, false)) }
        compose.onNodeWithText("Згенерувати").assertIsEnabled()
    }

    private class DelayedNative : PasswordNative {
        val returned = CountDownLatch(1)
        val release = CountDownLatch(1)
        var bytes: ByteArray? = null
        private fun hold(result: ByteArray): ByteArray {
            bytes = result; returned.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            return result
        }
        override fun reveal(handle: Long, id: String) = hold(NativeBridge.reveal(handle, id))
        override fun generate(length: Int, types: Int) = hold(NativeBridge.generatePassword(length, types))
    }

    @Test fun entryCopyReturningAfterLockDoesNotOverwriteClipboard() {
        val native = DelayedNative()
        withVault(native) { vm ->
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            main {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture", "new-ui-test-only"))
                vm.navigate(Screen.Detail, id); vm.copyEntryPassword(id)
            }
            assertTrue(native.returned.await(10, TimeUnit.SECONDS))
            main { vm.lock() }
            native.release.countDown()
            compose.waitUntil(10_000) { native.bytes!!.all { it == 0.toByte() } }
            main { assertEquals("new-ui-test-only", clipboard.primaryClip!!.getItemAt(0).text.toString()) }
        }
    }

    @Test fun generationReturningAfterLockOrDismissDoesNotRestoreSecret() {
        for (lock in listOf(false, true)) {
            val native = DelayedNative()
            withVault(native) { vm ->
                main { vm.navigate(Screen.Edit); vm.openGenerator(); vm.generatePassword() }
                assertTrue(native.returned.await(10, TimeUnit.SECONDS))
                main { if (lock) vm.lock() else vm.closeGenerator() }
                native.release.countDown()
                compose.waitUntil(10_000) { native.bytes!!.all { it == 0.toByte() } }
                assertNull(vm.ui.value.generated)
                assertFalse(vm.ui.value.generatorOpen)
            }
        }
    }
    @Test fun lateCopyAfterBackgroundAndQuickReturnCannotOverwriteClipboard() {
        val native = DelayedNative()
        withVault(native) { vm ->
            val owner = Any()
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            main {
                vm.onForeground(owner); vm.setAutoLockSeconds(30)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture", "grace-new-test-only"))
                vm.navigate(Screen.Detail, id); vm.copyEntryPassword(id)
            }
            assertTrue(native.returned.await(10, TimeUnit.SECONDS))
            main { vm.onBackground(owner); vm.onForeground(owner) }
            native.release.countDown()
            compose.waitUntil(10_000) { native.bytes!!.all { it == 0.toByte() } }
            main {
                assertEquals("grace-new-test-only", clipboard.primaryClip!!.getItemAt(0).text.toString())
                assertNull(vm.ui.value.revealed)
                assertEquals(Screen.Detail, vm.ui.value.screen)
            }
        }
    }

    @Test fun generationFinishingDuringGraceCannotRestoreGeneratorOrSecret() {
        val native = DelayedNative()
        withVault(native) { vm ->
            val owner = Any()
            main { vm.onForeground(owner); vm.setAutoLockSeconds(30); vm.navigate(Screen.Edit); vm.openGenerator(); vm.generatePassword() }
            assertTrue(native.returned.await(10, TimeUnit.SECONDS))
            main { vm.onBackground(owner) }
            native.release.countDown()
            compose.waitUntil(10_000) { native.bytes!!.all { it == 0.toByte() } }
            assertNull(vm.ui.value.generated)
            assertFalse(vm.ui.value.generatorOpen)
            assertEquals(Screen.Entries, vm.ui.value.screen)
            assertTrue(vm.ui.value.entries.isNotEmpty())
            main { vm.onForeground(owner) }
        }
    }

}
