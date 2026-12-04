package org.pqvault.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
}
