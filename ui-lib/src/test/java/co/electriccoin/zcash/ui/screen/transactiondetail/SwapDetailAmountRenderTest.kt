package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.near.SwapOutputProvenanceFixture
import co.electriccoin.zcash.ui.common.model.near.SwapType
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.ZashiSwapQuoteHeader
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import java.math.BigDecimal
import kotlin.test.assertNotNull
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
    fun missingFiatAddsNoMaskAndKnownZeroFiatStaysVisible() {
        val origin = SwapCatalogTestFixture.nativeZec
        val external = SwapCatalogTestFixture.externalAssets.first()
        val icon = imageRes(R.drawable.ic_chain_placeholder)
        val destination = external.copy(tokenIcon = icon, blockchain = external.blockchain.copy(chainIcon = icon))
        val fixture = SwapOutputProvenanceFixture.status(
            origin, destination, "fixture-deposit", SwapType.EXACT_INPUT,
            hasExecutedAmount = true, hasExecutedUsd = false, reportedOutput = BigDecimal.ZERO,
        )
        val details = assertNotNull(fixture.response.swapDetails).copy(
            amountIn = BigDecimal("50000000"),
            amountOutUsd = BigDecimal.ZERO,
        )
        val settled = fixture.copy(response = fixture.response.copy(swapDetails = details))
        val header = CommonTransactionDetailMapper().createTransactionDetailQuoteHeaderState(
            settled, origin, destination,
        )
        val showBalances = mutableStateOf(true)
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK, balancesAvailable = showBalances.value) {
                ZashiSwapQuoteHeader(state = header)
            }
        }

        compose.onNodeWithText("0.50").assertIsDisplayed()
        compose.onNodeWithText("$0.00").assertIsDisplayed()

        compose.runOnIdle { showBalances.value = false }
        compose.onAllNodesWithText("-----", useUnmergedTree = true).assertCountEquals(3)
    }
}
