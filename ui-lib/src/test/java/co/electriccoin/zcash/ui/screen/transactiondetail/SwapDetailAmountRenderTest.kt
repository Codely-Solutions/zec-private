package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.component.SwapTokenAmountState
import co.electriccoin.zcash.ui.design.component.ZashiSwapQuoteHeader
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapDetailAmountRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun missingFiatKeepsTheTokenAmountAndKnownZeroFiatVisible() {
        val tokenIcon = imageRes(R.drawable.ic_chain_placeholder)
        val observed = SwapTokenAmountState(
            amount = stringRes("0.5"),
            fiatAmount = null,
            token = stringRes("ZEC"),
            chain = stringRes("Zcash"),
            bigIcon = tokenIcon,
            smallIcon = tokenIcon,
        )
        val zero = observed.copy(amount = stringRes("0"), fiatAmount = stringRes("$0.00"), token = stringRes("USDC"))
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                ZashiSwapQuoteHeader(state = SwapQuoteHeaderState(from = observed, to = zero))
            }
        }

        compose.onNodeWithText("0.5").assertIsDisplayed()
        compose.onNodeWithText("$0.00").assertIsDisplayed()
    }
}
