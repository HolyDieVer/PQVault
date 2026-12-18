package org.pqvault.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import java.io.File
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LockScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun startupOffersCreateAndOpenBeforeAskingForAPassword() {
        compose.onNodeWithText("Створити базу").assertIsDisplayed()
        compose.onNodeWithText("Відкрити файл").assertIsDisplayed()
        compose.onNodeWithText("Майстер-пароль").assertDoesNotExist()
        compose.onNodeWithText("PQVault").assertIsDisplayed()
    }

    @Test fun cancellingCreationPickerReturnsToTheFileActions() {
        Intents.init()
        try {
            Intents.intending(hasAction(Intent.ACTION_CREATE_DOCUMENT))
                .respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
            compose.onNodeWithText("Створити базу").performClick()
            Intents.intended(hasAction(Intent.ACTION_CREATE_DOCUMENT))
            compose.onNodeWithText("Створити базу").assertIsDisplayed()
            compose.onNodeWithText("Відкрити файл").assertIsDisplayed()
        } finally { Intents.release() }
    }

    @Test fun cancellingOpenPickerDoesNotOpenAnEmptyVault() {
        Intents.init()
        try {
            Intents.intending(hasAction(Intent.ACTION_OPEN_DOCUMENT))
                .respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
            compose.onNodeWithText("Відкрити файл").performClick()
            Intents.intended(hasAction(Intent.ACTION_OPEN_DOCUMENT))
            compose.onNodeWithText("Майстер-пароль").assertDoesNotExist()
            compose.onNodeWithText("Відкрити файл").assertIsDisplayed()
        } finally { Intents.release() }
    }

    @Test fun backgroundingClearsAnUnsubmittedMasterPassword() {
        val fixture = File(compose.activity.filesDir, "vault.pqv")
        if (!fixture.exists()) {
            val handle = PqcTestVaultNative.create("ui-test-only".toByteArray())
            try {
                val bytes = NativeBridge.save(handle)
                PqcTestVaultNative.installPackage(File(compose.activity.noBackupFilesDir, "pqc"), bytes)
                fixture.writeBytes(bytes)
            } finally { NativeBridge.close(handle) }
        }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Відкрити базу у внутрішньому сховищі").performClick()
        compose.onNodeWithText("Майстер-пароль").performTextInput("test-only-unsubmitted")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Майстер-пароль").assertTextEquals("Майстер-пароль", "")
        compose.onNodeWithText("Розблокувати").assertIsNotEnabled()
    }
}
