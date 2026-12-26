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
