package co.electriccoin.zcash.ui.screen.authentication.view

import androidx.biometric.BiometricPrompt
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationResult
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w320dp-h480dp")
class UnlockGuidanceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lockoutExplainsTheWaitAndOffersOneKey() {
        var taps = 0
        compose.setContent {
            ZcashTheme {
                AppAccessAuthentication(
                    onRetry = { taps++ },
                    showAuthLogo = true,
                    welcomeAnimVisibility = true,
                    failure = AuthenticationResult.Error(BiometricPrompt.ERROR_LOCKOUT),
                )
            }
        }
        compose.onNodeWithText("Too many attempts", substring = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNode(hasClickAction()).performScrollTo().performClick()
        assertEquals(1, taps)
        assertEquals(R.string.unlock_device_first, unlockGuidance(BiometricPrompt.ERROR_LOCKOUT_PERMANENT))
        assertEquals(R.string.unlock_sensor, unlockGuidance(BiometricPrompt.ERROR_HW_UNAVAILABLE))
        assertEquals(R.string.unlock_timeout, unlockGuidance(BiometricPrompt.ERROR_TIMEOUT))
        assertEquals(R.string.authentication_failed_welcome_subtitle, unlockGuidance(null))
    }
}
