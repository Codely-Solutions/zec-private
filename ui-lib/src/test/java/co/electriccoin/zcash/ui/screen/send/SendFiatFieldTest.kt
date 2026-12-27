package co.electriccoin.zcash.ui.screen.send

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import kotlin.test.assertEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.refreshFiat
import co.electriccoin.zcash.ui.screen.send.model.refreshSend
import co.electriccoin.zcash.ui.screen.send.view.SendFormAmountTextField
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.design.util.getString
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import org.robolectric.RuntimeEnvironment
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
    fun movingTheCursorInTheOtherCurrencyCannotEditAPayment() {
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 400.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val exact = AmountState.newFromZec("0.000075", "", true, rate)
        val typed = AmountState.newFromFiat("0.03", true, rate)
        val amount = mutableStateOf(exact)
        compose.setContent {
            ZcashTheme {
                SendFormAmountTextField(amount.value, ImeAction.Done, true, rate, { amount.value = it }, null)
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[1].performTextInputSelection(TextRange(1))
        compose.runOnIdle {
            assertEquals(exact, amount.value)
            amount.value = typed
        }
        fields[0].performTextInputSelection(TextRange(1))
        compose.runOnIdle { assertEquals(typed, amount.value) }
    }

    @Test
    fun restoredRoundedPaymentKeepsTypedFiatAndDisclosesRounding() {
        val context = RuntimeEnvironment.getApplication()
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 400.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val typed = AmountState.newFromFiat("0.03", false, rate)
        val saver = AmountState.getSaver(context)
        val saved = with(saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(typed) }
        val restored = requireNotNull(saver.restore(requireNotNull(saved)))
        val stale = rate.copy(isStale = true)
        val expired = assertIs<AmountState.Valid>(restored.refreshSend(context, true, stale))
        assertEquals(true, expired.rounded)
        assertEquals("0.03", expired.fiatValue.getString(context))
        assertEquals(Zatoshi(5_000), expired.zatoshi)
        val refreshed = restored.refreshSend(context, true, rate)
        assertEquals(typed, refreshed)
        assertEquals(Zatoshi(5_000), assertIs<AmountState.Valid>(refreshed).zatoshi)
        compose.setContent {
            ZcashTheme {
                SendFormAmountTextField(refreshed, ImeAction.Done, true, rate, {}, null)
            }
        }
        compose.onNodeWithText("rounded down", substring = true).assertIsDisplayed()
        val fiat = compose.onAllNodes(hasSetTextAction())[1]
        assertEquals("0.03", fiat.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun restoredFiatCannotBeReinterpretedInAnotherCurrency() {
        val context = RuntimeEnvironment.getApplication()
        val usd = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val eur = FiatCurrency("EUR")
        val changed = usd.copy(
            expectedCurrency = eur,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 50.0, eur),
        )
        val typed = AmountState.newFromFiat("100", false, usd)
        val saver = AmountState.getSaver(context)
        val zero = AmountState.newFromZec("0", "0", true, usd, AmountField.FIAT, "USD")
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val savedZero = with(saver) { scope.save(zero) }
        val restoredZero = requireNotNull(saver.restore(requireNotNull(savedZero)))
        val invalid = assertIs<AmountState.Invalid>(restoredZero.refreshFiat(context, true, usd))
        assertEquals("0", invalid.fiatValue.getString(context))
        val saved = with(saver) { scope.save(typed) }
        val restored = requireNotNull(saver.restore(requireNotNull(saved)))
        val unavailable = restored.refreshFiat(context, false, ExchangeRateState.OptedOut)
        assertEquals(typed, unavailable.refreshFiat(context, false, usd))
        val cleared = assertIs<AmountState.Invalid>(unavailable.refreshFiat(context, false, changed))
        assertEquals("", cleared.fiatValue.getString(context))
    }

    @Test
    fun prefillUsesTheRateAtDeliveryEvenWhenTheRecipientDoesNotChange() {
        val start = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val rate = mutableStateOf(start)
        val pending = CompletableDeferred<AddressType>()
        val draft = PrefillSendUseCase.Draft(
            PrefillSendData.All(Zatoshi(100_000_000), "same", null, null), Job()
        ) { true }
        val source = mockk<PrefillSendUseCase> { every { observe("send", null) } returns flowOf(draft) }
        val vm = mockk<SendViewModel> { coEvery { acceptPrefill(draft) } coAnswers { pending.await() } }
        var delivered: AmountState? = null
        compose.setContent {
            ApplySendPrefill("send", null, source, vm, rate.value) { _, amount -> delivered = amount }
        }
        compose.runOnIdle {
            coVerify(exactly = 1) { vm.acceptPrefill(draft) }
            val refreshed = FiatCurrencyConversion(Clock.System.now(), 200.0, FiatCurrency.USD)
            rate.value = start.copy(currencyConversion = refreshed)
        }
        compose.runOnIdle { pending.complete(AddressType.Unified) }
        compose.runOnIdle {
            val context = RuntimeEnvironment.getApplication()
            val amount = assertIs<AmountState.Valid>(delivered)
            assertEquals(200.0, amount.fiatValue.getString(context).toDouble())
            coVerify(exactly = 1) { vm.acceptPrefill(draft) }
            draft.job.cancel()
        }
    }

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
