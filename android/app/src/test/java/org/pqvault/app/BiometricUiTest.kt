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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    @Test fun unlockFingerprintClearsTheMasterInputAndOnlyRunsWhenEnabled() {
        setContent { MaterialTheme {
            VaultApp(VaultUiState(screen = Screen.Unlock, hasVault = true, canBiometricUnlock = true,
                canReturnToCurrent = true), vm, {}, {}, {})
        } }
        compose.onNode(hasSetTextAction()).performTextInput("Synthetic master")
        compose.onNodeWithTag("biometric-unlock").performClick()
        verify(vm).unlockBiometric()
        compose.onNode(hasSetTextAction()).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("Повернутися до поточної бази").performClick()
        verify(vm).returnToCurrent()
    }

    @Test fun compactUnlockLayoutDisablesTheFingerprintDuringAnOperation() {
        setContent { MaterialTheme { Box(Modifier.fillMaxWidth().height(280.dp)) {
            VaultApp(VaultUiState(screen = Screen.Unlock, hasVault = true, busy = true,
                canBiometricUnlock = true), vm, {}, {}, {})
        } } }
        compose.onNodeWithTag("biometric-unlock").assertIsNotEnabled()
        verify(vm, never()).unlockBiometric()
    }

    @Test fun settingsControlsReflectAvailabilityAndSubmitOnlyAFreshMaster() {
        setContent { MaterialTheme {
            BiometricSettings(VaultUiState(biometricAvailable = true, biometricEnabled = true,
                biometricSettingsOpen = true), vm)
        } }
        compose.onNodeWithText("Продовжити").assertIsNotEnabled()
        compose.onNodeWithTag("biometric-master").performTextInput("Synthetic fresh master")
        compose.onNodeWithText("Продовжити").performClick()
        val captured = mockingDetails(vm).invocations.single { it.method.name == "enrollBiometric" }.arguments[0] as ByteArray
        assertEquals("Synthetic fresh master", captured.toString(Charsets.UTF_8))
        captured.fill(0)
        compose.onNodeWithTag("biometric-master").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("Скасувати").performClick()
        verify(vm).closeBiometricSettings()
    }

    @Test fun unavailableAndBusyBiometricsShowTheReasonAndDisableActions() {
        setContent { MaterialTheme {
            BiometricSettings(VaultUiState(biometricAvailable = false, biometricEnabled = true, busy = true), vm)
        } }
        compose.onNodeWithText("Потрібні Android 11+ і біометрія телефона.").assertExists()
        compose.onNodeWithTag("biometric-settings").assertIsNotEnabled()
        compose.onNodeWithTag("biometric-disable").assertIsNotEnabled()
    }

    @Test fun enabledSettingsButtonsInvokeEnrollmentAndRemoval() {
        setContent { MaterialTheme {
            BiometricSettings(VaultUiState(biometricAvailable = true, biometricEnabled = true), vm)
        } }
        compose.onNodeWithTag("biometric-settings").performClick()
        compose.onNodeWithTag("biometric-disable").performClick()
        verify(vm).openBiometricSettings(); verify(vm).disableBiometric()
    }

    @Test fun settingsScreenIncludesBiometricAndAutoLockControls() {
        setContent { MaterialTheme {
            VaultApp(VaultUiState(screen = Screen.Settings, biometricAvailable = true), vm, {}, {}, {})
        } }
        compose.onNodeWithTag("biometric-settings").assertExists()
        compose.onNodeWithTag("auto-lock-seconds").assertExists()
    }
}
