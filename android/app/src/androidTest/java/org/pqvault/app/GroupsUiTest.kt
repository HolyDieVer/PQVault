package org.pqvault.app

import android.app.Application
import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.DpSize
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

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class GroupsUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groupId = "11111111-1111-4111-8111-111111111111"
    private val entryId = "22222222-2222-4222-8222-222222222222"
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
    }
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    private fun withVault(action: (VaultViewModel) -> Unit) {
        val directory = File(context.cacheDir, "group-ui-${System.nanoTime()}").apply { mkdirs() }
        val handle = PqcTestVaultNative.create("groups-ui-test-master".toByteArray())
        try {
            NativeBridge.upsertCategory(handle, """{"id":"$groupId","name":"Тестова група","icon_id":"bank"}""")
            NativeBridge.upsert(handle, """{"id":"$entryId","title":"Synthetic group member","username":"test-only","password":"group-test-only","url":"","notes":"","category":"$groupId","icon_id":"discord","created_at":1,"modified_at":1}""")
            PqcTestVaultNative.writeFixture(directory, NativeBridge.save(handle))
        } finally { NativeBridge.close(handle) }
        val vm = VaultViewModel(FixtureApplication(context, directory))
        try {
            main { vm.selectLegacy(); vm.unlock("groups-ui-test-master".toByteArray()); vm.setForeground(true) }
            runBlocking { withTimeout(30_000) { vm.ui.first { it.screen == Screen.Entries } } }
            action(vm)
        } finally { main { vm.setForeground(false); vm.lock() }; directory.deleteRecursively() }
    }

    @Test fun openGroupEditItsNameAndIconThenReturnAndLeaveEntryUngrouped() = withVault { vm ->
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
        }
        compose.onNodeWithTag("vault-list").performScrollToNode(hasText("Тестова група"))
        compose.onNodeWithText("Тестова група").performClick()
        compose.onNodeWithText("Synthetic group member").assertExists()
        compose.onNodeWithContentDescription("Редагувати групу").performClick()
        compose.onNodeWithTag("group-name").performTextReplacement("Нова група")
        compose.onNodeWithText("Значок: Банк").performClick()
        compose.onNodeWithText("Steam®").performClick()
        compose.onNodeWithText("Зберегти").performClick()
        compose.waitUntil(30_000) { !vm.ui.value.busy && vm.ui.value.categories[groupId]?.name == "Нова група" }
        assertEquals("steam", vm.ui.value.categories.getValue(groupId).iconId)
        assertEquals(groupId, vm.ui.value.entries.single().category)
        compose.onNodeWithText("Synthetic group member").performClick()
        compose.onNodeWithText("Редагувати").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Обрати групу").performScrollTo().performClick()
        compose.onNodeWithText("Без групи").performClick()
        compose.onNodeWithText("Зберегти").performScrollTo().performClick()
        compose.waitUntil(30_000) { !vm.ui.value.busy && vm.ui.value.entries.single().category == null }
        compose.onNodeWithContentDescription("До груп").performClick()
        compose.onNodeWithTag("vault-list").performScrollToNode(hasText("Без групи"))
        compose.onNodeWithText("Без групи").performClick()
        compose.onNodeWithText("Synthetic group member").assertExists()
        assertEquals("discord", vm.ui.value.entries.single().iconId)
        main { vm.lock(); vm.saveGroup(groupId, "Late mutation", "key") }
        assertTrue(vm.ui.value.entries.isEmpty())
        assertTrue(vm.ui.value.categories.isEmpty())
        assertEquals(EntryFilter.Groups, vm.ui.value.entryFilter)
        compose.onNodeWithContentDescription("Скопіювати пароль").assertDoesNotExist()
    }

    @Test fun settingsAndLockStayAtTopWhileAddingStaysBelowCompactSearch() = withVault { vm ->
        compose.setContent {
            val state by vm.ui.collectAsState()
            MaterialTheme { VaultApp(state, vm, {}, {}, {}) }
        }
        val gear = compose.onNodeWithContentDescription("Налаштування").fetchSemanticsNode().boundsInRoot
        val lock = compose.onNodeWithContentDescription("Заблокувати базу").fetchSemanticsNode().boundsInRoot
        val search = compose.onNodeWithTag("vault-search").fetchSemanticsNode().boundsInRoot
        val add = compose.onNodeWithText("Додати запис").fetchSemanticsNode().boundsInRoot
        assertTrue(gear.left < lock.left)
        assertEquals(gear.top, lock.top, 1f)
        assertTrue(gear.bottom <= search.top)
        assertTrue(add.top > search.bottom)
        compose.onNodeWithText("Групи").assertDoesNotExist()
        compose.onNodeWithText("Усі записи").assertDoesNotExist()
        compose.onNodeWithTag("vault-search").performTextInput("not-present")
        compose.onNodeWithText("Тестова група").assertDoesNotExist()
        compose.onNodeWithContentDescription("Усі записи").performClick()
        compose.onNodeWithText("Synthetic group member").assertExists()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithTag("auto-lock-seconds").performScrollTo().performTextReplacement("45")
        compose.onNodeWithText("Застосувати").performScrollTo().performClick()
        assertEquals(45, vm.ui.value.autoLockSeconds)
        main { vm.setAutoLockSeconds(30) }
    }

    @Test fun graceClearsRevealedBytesAndAllowsQuickReturnButManualLockClosesAtOnce() = withVault { vm ->
        val owner = Any()
        main { vm.onForeground(owner); vm.setAutoLockSeconds(30); vm.navigate(Screen.Detail, entryId); vm.reveal(entryId) }
        compose.waitUntil(10_000) { vm.ui.value.revealed != null }
        val revealed = vm.ui.value.revealed!!
        main { vm.onBackground(owner) }
        assertTrue(revealed.all { it == 0.toByte() })
        assertNull(vm.ui.value.revealed)
        assertEquals(Screen.Detail, vm.ui.value.screen)
        assertEquals(1, vm.ui.value.entries.size)
        main { vm.onForeground(owner) }
        assertEquals(Screen.Detail, vm.ui.value.screen)
        main { vm.lock() }
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertTrue(vm.ui.value.entries.isEmpty())
    }

    @Test fun immediateSettingAndActivityOverlapDoNotLockNewerForegroundOwner() = withVault { vm ->
        val older = Any(); val newer = Any()
        main { vm.onForeground(older); vm.onForeground(newer); vm.setAutoLockSeconds(0); vm.onBackground(older) }
        assertEquals(Screen.Entries, vm.ui.value.screen)
        main { vm.onBackground(newer) }
        assertEquals(Screen.Unlock, vm.ui.value.screen)
        assertTrue(vm.ui.value.entries.isEmpty())
        main { vm.onForeground(newer); vm.setAutoLockSeconds(30) }
    }

    @Test fun pressFeedbackKeepsTheTouchTargetAndDoesNotDelayTheAction() {
        var clicks = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme { CompactIconAction("Motion test action", R.drawable.pq_icon_plus) { clicks++ } }
        }
        val action = compose.onNodeWithContentDescription("Motion test action")
        action.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(64)
        action.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        action.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    private data class Viewport(val width: Int, val height: Int, val font: Float, val dark: Boolean)
    @Test fun compactActionsRemainAccessibleOnSmallLandscapeAndLargeFontInBothThemes() = withVault { vm ->
        var viewport by mutableStateOf(Viewport(320, 480, 1f, false))
        compose.setContent {
            val state by vm.ui.collectAsState()
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(viewport.width.dp, viewport.height.dp)) then
                    DeviceConfigurationOverride.FontScale(viewport.font) then DeviceConfigurationOverride.DarkMode(viewport.dark)
            ) {
                MaterialTheme(colorScheme = vaultColorScheme(viewport.dark)) {
                    Surface { VaultApp(state, vm, {}, {}, {}) }
                }
            }
        }
        for (dark in listOf(false, true)) for ((width, height) in listOf(320 to 480, 640 to 320)) for (font in listOf(1f, 2f)) {
            main { viewport = Viewport(width, height, font, dark); vm.openEntries(EntryFilter.Groups) }
            compose.onNodeWithText("Додати запис").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Додати групу").assertIsEnabled().assertHeightIsAtLeast(48.dp)
            main { vm.navigate(Screen.Detail, entryId) }
            compose.onNodeWithContentDescription("Скопіювати пароль").performScrollTo()
                .assertIsDisplayed().assertIsEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("••••••••••••").assertIsDisplayed()
            main { vm.navigate(Screen.Edit); vm.openGenerator() }
            compose.onNodeWithContentDescription("Скопіювати").performScrollTo()
                .assertIsNotEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Згенерувати").performScrollTo().assertIsEnabled()
            main { vm.closeGenerator() }
        }
    }
}
