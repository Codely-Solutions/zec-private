package co.electriccoin.zcash.ui.screen.send

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import kotlin.test.assertEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.input.ImeAction
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.view.SendFormAmountTextField
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertIs
import kotlin.time.Clock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class SendFiatFieldTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun correctingAnInvalidPublicFiatAmountRemovesTheError() {
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val amount = mutableStateOf(AmountState.newFromFiat("100", true, rate))
        compose.setContent {
            ZcashTheme {
                SendFormAmountTextField(
                    amount.value, ImeAction.Done, true, rate, { amount.value = it }, null,
                )
            }
        }
        val fiat = compose.onAllNodes(hasSetTextAction())[1]
        fiat.performTextReplacement("0")
        compose.onNodeWithText("Invalid amount").assertIsDisplayed()
        compose.runOnIdle { assertIs<AmountState.Invalid>(amount.value) }
        fiat.performTextReplacement("50")
        compose.onNodeWithText("Invalid amount").assertDoesNotExist()
        compose.runOnIdle { assertIs<AmountState.Valid>(amount.value) }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("0")
        compose.onNodeWithText("Invalid amount").assertIsDisplayed()
        assertEquals("", fiat.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }
}
