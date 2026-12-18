package org.pqvault.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real Activity wiring, using only the read-only encrypted synthetic provider. */
@RunWith(AndroidJUnit4::class)
class AutoLockActivityTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val appearance = context.getSharedPreferences("appearance", 0)
    private val hadTimeout = appearance.contains("auto-lock-seconds")
    private val priorTimeout = runCatching { appearance.getInt("auto-lock-seconds", 30) }.getOrDefault(30)

    @Before fun prepare() {
        PqcTestVaultNative.installPackage(File(context.noBackupFilesDir, "pqc"), PqcTestVaultNative.readOnlyBytes)
        Intents.init()
    }
    @After fun cleanup() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val edit = appearance.edit()
            if (hadTimeout) edit.putInt("auto-lock-seconds", priorTimeout) else edit.remove("auto-lock-seconds")
            edit.apply()
        }
        Intents.release()
    }
    private fun setTimeout(seconds: Int) {
        compose.onNodeWithTag("auto-lock-seconds").performScrollTo().performTextReplacement(seconds.toString())
        compose.onNodeWithText("Застосувати").performScrollTo().performClick()
    }

    @Test fun stopStartAndRecreateRetainSessionButHidePasswordAndExpiryRequiresUnlock() {
        val uri = Uri.parse("content://org.pqvault.app.test.readonly/vault")
        Intents.intending(hasAction(Intent.ACTION_OPEN_DOCUMENT)).respondWith(
            android.app.Instrumentation.ActivityResult(Activity.RESULT_OK,
                Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)))
        compose.onNodeWithText("Відкрити файл").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("legacy-test-only")
        compose.onNodeWithText("Розблокувати").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("vault-search").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Налаштування").performClick()
        // Apply two distinct values so both clicks are enabled regardless of existing preference.
        setTimeout(if (priorTimeout == 45) 60 else 45)
        setTimeout(30)
        compose.onNodeWithContentDescription("До списку").performClick()
        compose.onNodeWithContentDescription("Усі записи").performClick()
        compose.onNodeWithText("Synthetic account").performClick()
        compose.onNodeWithContentDescription("Показати пароль на 10 секунд").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("fixture password").fetchSemanticsNodes().isNotEmpty() }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("••••••••••••").assertIsDisplayed()
        compose.onNodeWithText("fixture password").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithContentDescription("Скопіювати пароль").assertIsEnabled()
        compose.onNodeWithText("Майстер-пароль").assertDoesNotExist()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        setTimeout(1)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(1_500)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Майстер-пароль").assertExists()
        compose.onNodeWithContentDescription("Скопіювати пароль").assertDoesNotExist()
    }
}
