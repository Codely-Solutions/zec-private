package co.electriccoin.zcash.ui.screen.send

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.fromZecString
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.refreshFiat
import co.electriccoin.zcash.ui.screen.send.model.refreshSend
import co.electriccoin.zcash.ui.screen.send.view.PaymentLinkAction
import co.electriccoin.zcash.ui.screen.send.view.SendFormAmountTextField
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class SendFiatFieldTest {
    @get:Rule
    val compose = createComposeRule()

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test
    fun bothAmountsRequestDecimalInputAndAcceptFractionalValues() {
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val amount = mutableStateOf(AmountState.newFromZec("", "", true, rate))
        val editors = mutableListOf<EditorInfo>()
        compose.setContent {
            InterceptPlatformTextInput(
                interceptor = { request, _ ->
                    val editor = EditorInfo()
                    request.createInputConnection(editor)
                    editors.add(editor)
                    awaitCancellation()
                }
            ) {
                ZcashTheme {
                    SendFormAmountTextField(amount.value, ImeAction.Next, true, rate, { amount.value = it }, null)
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        listOf("0.01" to 1_000_000L, "1,25" to 1_250_000L).forEachIndexed { index, (input, expected) ->
            compose.runOnIdle { editors.clear() }
            fields[index].performClick()
            compose.runOnIdle {
                val editor = editors.last()
                assertEquals(InputType.TYPE_CLASS_NUMBER, editor.inputType and InputType.TYPE_MASK_CLASS)
                val decimal = InputType.TYPE_NUMBER_FLAG_DECIMAL
                assertEquals(decimal, editor.inputType and decimal)
                assertEquals(EditorInfo.IME_ACTION_NEXT, editor.imeOptions and EditorInfo.IME_MASK_ACTION)
            }
            fields[index].performTextReplacement(input)
            compose.runOnIdle { assertEquals(Zatoshi(expected), assertIs<AmountState.Valid>(amount.value).zatoshi) }
        }
    }

    @Test
    fun reviewParserMatchesTheDisplayedAmountAcrossSeparatorsAndPrecision() {
        val context = RuntimeEnvironment.getApplication()
        for (value in listOf("0,000000010", "0.01", "1.", "1,234.56789", "0.00000001", "21000000")) {
            val input = AmountState.newFromZec(value, "", true, ExchangeRateState.OptedOut)
            val form = assertIs<AmountState.Valid>(input)
            val displayed = form.value.getString(context)
            assertEquals(form.zatoshi, Zatoshi.fromZecString(displayed, NUMBER_FORMAT_LOCALE), value)
        }
    }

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
        val currentRate = mutableStateOf(rate)
        compose.setContent {
            ZcashTheme {
                SendFormAmountTextField(refreshed, ImeAction.Done, true, currentRate.value, {}, null)
            }
        }
        compose.onNodeWithText("rounded down to about 0.02 USD", substring = true).assertIsDisplayed()
        compose.runOnIdle { currentRate.value = stale }
        compose.onNodeWithText("0.02 USD", substring = true).assertDoesNotExist()
        compose.onNodeWithText("The ZEC amount is rounded down. Check it before sending.").assertIsDisplayed()
        compose.runOnIdle { currentRate.value = rate }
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
    fun staleFiatOnlyDraftRequiresSeparateClearAndReviewTaps() {
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val stale = rate.copy(isStale = true)
        val typed = AmountState.newFromFiat("999999999999", false, rate)
        val amount = mutableStateOf(typed.refreshSend(RuntimeEnvironment.getApplication(), false, stale))
        val memo = mutableStateOf(MemoState.new(""))
        var reviews = 0
        compose.setContent {
            ZcashTheme {
                PaymentLinkAction(amount.value, memo.value, stale, { amount.value = it }, { memo.value = it }) {
                    reviews++
                }
            }
        }
        compose.onNodeWithText("Clear amount and message").performClick()
        compose.runOnIdle {
            assertEquals(0, reviews)
            assertEquals(true, amount.value.fiatValue.isEmpty())
            val scope = androidx.compose.runtime.saveable.SaverScope { true }
            memo.value = with(MemoState.Saver) {
                requireNotNull(restore(requireNotNull(scope.save(MemoState.new("x".repeat(4097))))))
            }
            assertIs<MemoState.TooLong>(memo.value)
        }
        compose.onNodeWithText("Clear amount and message").performClick()
        compose.runOnIdle { assertEquals(MemoState.new(""), memo.value) }
        compose.onNodeWithText("Review payment link").performClick()
        compose.runOnIdle { assertEquals(1, reviews) }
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
