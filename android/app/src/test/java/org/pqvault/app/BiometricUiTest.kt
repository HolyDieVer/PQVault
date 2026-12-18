package org.pqvault.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.android.controller.ActivityController

@RunWith(JniRobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class BiometricUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val vm = mock(VaultViewModel::class.java)
    private lateinit var activity: ActivityController<ComponentActivity>

    @Before fun createTestActivity() {
        compose.runOnUiThread {
            activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        }
    }

    @After fun destroyTestActivity() {
        compose.runOnUiThread { activity.close() }
    }

    private fun setContent(content: @Composable () -> Unit) {
        compose.runOnUiThread { activity.get().setContent(content = content) }
    }

    @Test fun unlockHasNoBiometricActionEvenIfStaleUiFlagsAreTrue() {
        setContent { MaterialTheme {
            VaultApp(VaultUiState(screen = Screen.Unlock, hasVault = true, canBiometricUnlock = true), vm, {}, {}, {})
        } }
        compose.onNodeWithTag("biometric-unlock").assertDoesNotExist()
        compose.onNodeWithTag("pqc-vault-controls").assertExists()
        compose.onNodeWithTag("pqc-master-password").performTextInput("Synthetic master")
        compose.onNodeWithText("Розблокувати").performScrollTo().performClick()
        val input = mockingDetails(vm).invocations.single { it.method.name == "unlock" }.arguments[0] as ByteArray
        assertEquals("Synthetic master", input.toString(Charsets.UTF_8)); input.fill(0)
        compose.onNodeWithTag("pqc-master-password").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        verify(vm, never()).unlockBiometric()
    }

    @Test fun settingsExposeGraceButNoOldBiometricActions() {
        setContent { MaterialTheme {
            VaultApp(VaultUiState(screen = Screen.Settings, biometricAvailable = true, biometricEnabled = true), vm, {}, {}, {})
        } }
        compose.onNodeWithTag("biometric-settings").assertDoesNotExist()
        compose.onNodeWithTag("biometric-disable").assertDoesNotExist()
        compose.onNodeWithTag("auto-lock-seconds").assertExists()
    }

    @Test fun creationPromptsForFreshRepeatedMasterAfterPackagePreparation() {
        setContent { MaterialTheme {
            VaultApp(VaultUiState(screen = Screen.Unlock, pqcKeysPendingVerification = true), vm, {}, {}, {})
        } }
        compose.onNodeWithText("Повторіть майстер-пароль").assertExists()
        compose.onNodeWithTag("pqc-master-password").performTextInput("Synthetic repeated master")
        compose.onNodeWithText("Перевірити ключ і створити базу").performScrollTo().performClick()
        val input = mockingDetails(vm).invocations.single { it.method.name == "verifyPqcKeys" }.arguments[0] as ByteArray
        assertEquals("Synthetic repeated master", input.toString(Charsets.UTF_8)); input.fill(0)
        compose.onNodeWithTag("pqc-master-password").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}
