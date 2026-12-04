package co.electriccoin.zcash.ui.screen.home

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsMessage
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsMessageState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h850dp")
class ShieldFundsMessageViewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun bannerBodyAndShieldButtonHaveSeparateTouchTargets() {
        val actions = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                BlankSurface {
                    ShieldFundsMessage(
                        contentPadding = PaddingValues(),
                        state = ShieldFundsMessageState(
                            subtitle = stringRes("Fixture balance"),
                            onClick = { actions += "help" },
                            onButtonClick = { actions += "shield" },
                        ),
                    )
                }
            }
        }
        fun node(id: Int) = compose.onNodeWithText(
            RuntimeEnvironment.getApplication().getString(id),
            useUnmergedTree = true,
        )

        node(R.string.smartBanner_content_shield_title).assertIsDisplayed().performTouchInput { click() }
        node(R.string.smartBanner_content_shield_button).assertIsDisplayed().performTouchInput { click() }

        compose.runOnIdle { assertEquals(listOf("help", "shield"), actions) }
    }
}
