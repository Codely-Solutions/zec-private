package co.electriccoin.zcash.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cash.z.ecc.sdk.type.ZcashCurrency
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.request.model.AmountState
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.QrCodeState
import co.electriccoin.zcash.ui.screen.request.model.Request
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import co.electriccoin.zcash.ui.screen.request.view.RequestAmountView
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class RequestFiatRecoveryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unavailableRateKeepsTheFiatDraftAndShowsAnExplicitZecAction() {
        var actions = 0
        compose.setContent {
            ZcashTheme {
                RequestAmountView(
                    RequestState.Amount(
                        request = Request(
                            amountState = AmountState("25", RequestCurrency.FIAT, true),
                            memoState = MemoState.Valid("", 0, "0"),
                            qrCodeState = QrCodeState("", "0", memo = ""),
                        ),
                        exchangeRateState = ExchangeRateState.Data(isLoading = false, onRefresh = {}),
                        zcashCurrency = ZcashCurrency.ZEC,
                        onAmount = {},
                        onSwitch = {},
                        onBack = {},
                        canContinue = false,
                        onStartZecAmount = { actions++ },
                        onDone = {},
                    )
                )
            }
        }

        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText("25", substring = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.request_fiat_rate_unavailable)).assertIsDisplayed()
        val startInZec = compose.onNodeWithText(context.getString(R.string.request_start_new_zec_amount))
        startInZec.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, actions) }
    }
}
