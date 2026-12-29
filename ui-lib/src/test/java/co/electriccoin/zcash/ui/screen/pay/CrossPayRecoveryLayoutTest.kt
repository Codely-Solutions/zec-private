package co.electriccoin.zcash.ui.screen.pay

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.common.repository.SwapAssetsUnavailableException
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
class CrossPayRecoveryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun missingPriceShowsUnavailableAndOffersRetry() {
        var retries = 0
        val input = InternalStateImpl(
            address = "",
            selectedABContact = null,
            asset = null,
            amount = NumberTextFieldInnerState.fromAmount(BigDecimal.ONE),
            fiatAmount = NumberTextFieldInnerState(),
            slippage = DEFAULT_SLIPPAGE,
            isRequestingQuote = false,
            account = null,
            swapAssets = SwapAssetTestFixture.assetsData(data = emptyList(), error = SwapAssetsUnavailableException()),
            isEphemeralAddressLocked = false,
        )
        val actions = callbacks.copy(onTryAgainClick = { retries++ })
        val state = ExactOutputVMMapper().createState(input, actions)
        compose.setContent {
            ZcashTheme {
                PayView(state, BalanceWidgetState.emptyPreview, ZashiMainTopAppBarStateFixture.new())
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val help = context.getString(co.electriccoin.zcash.ui.R.string.crosspay_help_action)
        compose.onNodeWithContentDescription(help).assertIsDisplayed()
        val missing = context.getString(R.string.fiat_currency_conversion_rate_unavailable)
        compose.onNodeWithText(missing).performScrollTo().assertIsDisplayed()
        val retry = context.getString(R.string.disconnectHWWallet_tryAgain)
        compose.onNodeWithText(retry).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private val callbacks =
        ExactOutputStateCallbacks(
            onBack = {},
            onSwapInfoClick = {},
            onSwapAssetPickerClick = {},
            onSlippageClick = {},
            onRequestSwapQuoteClick = { _, _, _ -> },
            onTryAgainClick = {},
            onAddressChange = {},
            onTextFieldChange = { _, _, _ -> },
            onQrCodeScannerClick = {},
            onAddressBookClick = {},
            onDeleteSelectedContactClick = {},
        )
}
