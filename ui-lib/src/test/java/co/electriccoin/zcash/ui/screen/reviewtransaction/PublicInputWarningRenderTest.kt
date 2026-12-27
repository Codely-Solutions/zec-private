package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PublicInputWarningRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun invalidPaymentDismissesThePromptWithoutConsent() {
        val warning = PublicInputWarning()
        val visit = ScreenVisit()
        val valid = MutableStateFlow(true)
        var approved: Boolean? = null
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                PublicInputPrompt(warning, visit)
                LaunchedEffect(Unit) { approved = warning.confirm(visit, valid) }
            }
        }
        compose.onNodeWithText("Use public funds?").assertIsDisplayed()
        val stale = compose.runOnIdle { checkNotNull(warning.state.value) }
        valid.value = false
        compose.onNodeWithText("Use public funds?").assertDoesNotExist()
        compose.runOnIdle {
            stale.primaryAction.onClick()
            assertEquals(false, approved)
            assertEquals(null, warning.state.value)
        }
    }

    @Test
    fun showPublicInputDisclosureAndAllowCancellation() {
        val warning = PublicInputWarning()
        val visit = ScreenVisit()
        var approved: Boolean? = null
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                PublicInputPrompt(warning, visit)
                LaunchedEffect(Unit) { approved = warning.confirm(visit) }
            }
        }
        compose.onNodeWithText("Use public funds?").assertIsDisplayed()
        compose.onNodeWithText("Anyone can see", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Continue anyway").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, approved) }
    }
}
