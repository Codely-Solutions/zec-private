package co.electriccoin.zcash.ui.screen.authentication.view

import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import kotlin.test.assertTrue
import org.robolectric.annotation.GraphicsMode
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w320dp-h480dp")
class UnlockGuidanceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lockoutExplainsTheWaitAndOffersOneKey() {
        var taps = 0
        val lockout = BiometricPrompt.ERROR_LOCKOUT
        val result = mutableStateOf<AuthenticationResult>(AuthenticationResult.Error(lockout))
        compose.setContent {
            ZcashTheme {
                AppAccessAuthentication(
                    onRetry = {
                        taps++
                        result.value = AuthenticationResult.None
                        result.value = AuthenticationResult.Error(lockout)
                    },
                    result = result.value,
                )
            }
        }
        compose.onNodeWithText("Too many attempts", substring = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNode(hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        val key = compose.onNode(hasClickAction()).assertIsDisplayed()
        val pixels = key.captureToImage().toPixelMap()
        assertTrue((0 until pixels.height).any { y ->
            (0 until pixels.width).any { x -> pixels[x, y] != pixels[0, 0] }
        })
        key.performClick()
        compose.runOnIdle { assertEquals(2, taps) }
        assertEquals(R.string.unlock_device_first, unlockGuidance(BiometricPrompt.ERROR_LOCKOUT_PERMANENT))
        assertEquals(R.string.unlock_sensor, unlockGuidance(BiometricPrompt.ERROR_HW_UNAVAILABLE))
        assertEquals(R.string.unlock_timeout, unlockGuidance(BiometricPrompt.ERROR_TIMEOUT))
        assertEquals(R.string.authentication_failed_welcome_subtitle, unlockGuidance(null))
    }
}
