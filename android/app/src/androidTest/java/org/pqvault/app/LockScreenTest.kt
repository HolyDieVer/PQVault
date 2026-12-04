package org.pqvault.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performTextInput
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

    @Test fun emptyMasterPasswordDoesNotOpenVault() {
        compose.onNodeWithText("Мастер-пароль").assertIsDisplayed()
        compose.onNodeWithText("Прототип. Только тестовые данные.").assertIsDisplayed()
        compose.onNode(hasText("Разблокировать") or hasText("Создать хранилище")).assertIsNotEnabled()
        compose.onNodeWithText("PQVault").assertIsDisplayed()
    }

    @Test fun backgroundingClearsAnUnsubmittedMasterPassword() {
        compose.onNodeWithText("Мастер-пароль").performTextInput("test-only-unsubmitted")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Мастер-пароль").assertTextEquals("Мастер-пароль", "")
        compose.onNode(hasText("Разблокировать") or hasText("Создать хранилище")).assertIsNotEnabled()
    }
}
