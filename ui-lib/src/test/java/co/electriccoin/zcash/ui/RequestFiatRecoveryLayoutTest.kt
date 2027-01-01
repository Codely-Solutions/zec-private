package co.electriccoin.zcash.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.type.ZcashCurrency
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.exchangerate.widget.StyledExchangeBalance
import co.electriccoin.zcash.ui.screen.request.model.AmountState
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.QrCodeState
import co.electriccoin.zcash.ui.screen.request.model.Request
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import co.electriccoin.zcash.ui.screen.request.model.formatRequestZec
import co.electriccoin.zcash.ui.screen.request.view.RequestAmountView
import co.electriccoin.zcash.ui.screen.request.view.RequestView
import co.electriccoin.zcash.ui.screen.request.view.RequestMemoView
import co.electriccoin.zcash.ui.design.util.imageRes
import androidx.compose.material3.SnackbarHostState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class RequestFiatRecoveryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun requestExplainsAnOversizedMessageAndKeepsItEditable() {
        val memo = mutableStateOf(MemoState.new("é".repeat(257), "1"))
        val address = io.mockk.mockk<WalletAddress.Unified>(relaxed = true)
        compose.setContent {
            ZcashTheme {
                RequestMemoView(
                    RequestState.Memo(
                        icon = imageRes(R.drawable.ic_zec_round_full),
                        request = Request(
                            AmountState("1", RequestCurrency.ZEC, true),
                            memo.value,
                            QrCodeState("", "1", memo = ""),
                        ),
                        walletAddress = address,
                        zcashCurrency = ZcashCurrency.ZEC,
                        onMemo = { memo.value = it },
                        onDone = {},
                        onBack = {},
                    )
                )
            }
        }
        compose.onNodeWithText("Shorten your message. 514 bytes used, 512 allowed.")
            .performScrollTo().assertIsDisplayed()
        compose.runOnIdle { memo.value = MemoState.new("é", "1") }
        compose.onNodeWithText("2 of 512 bytes").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun longConversionsKeepTheNamedSwitchAndUnavailableRatesRemoveIt() {
        val currency = mutableStateOf(RequestCurrency.ZEC)
        val rate = FiatCurrencyConversion(kotlin.time.Clock.System.now(), 100.0, FiatCurrency.USD)
        val available = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                ZcashTheme {
                    RequestAmountView(
                        RequestState.Amount(
                            request = Request(
                                AmountState("20999999", currency.value, true, FiatCurrency.USD),
                                MemoState.Valid("", 0, "0"),
                                QrCodeState("", "0", ""),
                            ),
                            exchangeRateState = ExchangeRateState.Data(
                                isLoading = false, currencyConversion = rate.takeIf { available.value }, onRefresh = {}
                            ),
                            zcashCurrency = ZcashCurrency.ZEC,
                            onAmount = {},
                            onSwitch = { currency.value = it },
                            onBack = {},
                            onDone = {},
                        )
                    )
                }
            }
        }
        val app = RuntimeEnvironment.getApplication()
        fun switch(code: String) = compose.onNodeWithContentDescription(
            app.getString(R.string.request_switch_currency, code)
        )
        switch("USD").assertIsDisplayed().performClick()
        val converted = "209999.99".toBigDecimal().formatRequestZec(app)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(converted, substring = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        switch("ZEC").assertIsDisplayed().performClick()
        compose.runOnIdle { available.value = false }
        switch("USD").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.request_fiat_rate_unavailable)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun longRequestShowsEveryDigitAndWarnsAboutTheSharedMemo() {
        val amount = "20999999.99999999"
        val destination = "u1" + "1234567890".repeat(15)
        val address = io.mockk.mockk<WalletAddress.Unified> {
            io.mockk.every { this@mockk.address } returns destination
        }
        var copies = 0
        var shares = 0
        var backs = 0
        var exits = 0
        val state = RequestState.QrCode(
            accountName = stringRes("Ahorros"),
            receiverNotice = stringRes("View only"),
            icon = R.drawable.ic_zec_qr_shielded,
            request = Request(
                AmountState(amount, RequestCurrency.ZEC, true),
                MemoState.new("Lunch", amount),
                QrCodeState("synthetic-payment", amount, "Lunch"),
            ),
            walletAddress = address,
            onQrCodeShare = {},
            onSharePaymentLink = { shares++ },
            onCopyPaymentLink = { copies++ },
            onBack = { backs++ },
            onClose = { exits++ },
            zcashCurrency = ZcashCurrency.ZEC,
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                ZcashTheme { RequestView(state, SnackbarHostState()) }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(amount, substring = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithText("View only").assertIsDisplayed()
        compose.onNodeWithText("Ahorros", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.qr_address_show)).performScrollTo().performClick()
        compose.onNodeWithText(destination).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.qr_address_shorten)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.request_memo_disclosure)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Lunch", substring = true).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.request_share_link_memo))
            .assertIsDisplayed().performClick()
        assertEquals(1, shares)
        assertEquals(0, copies)
        compose.onNodeWithText(app.getString(R.string.request_copy_payment_link_memo))
            .performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, copies) }
        compose.onNodeWithContentDescription(app.getString(R.string.general_back)).performClick()
        compose.runOnIdle {
            assertEquals(1, backs)
            assertEquals(0, exits)
        }
        compose.onNodeWithContentDescription(app.getString(R.string.general_close)).performClick()
        compose.runOnIdle {
            assertEquals(1, backs)
            assertEquals(1, exits)
        }
        assertFalse(app.getString(R.string.qr_code_share_chooser_text, "ZEC").contains("https://"))
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun unavailableBalanceOffersAnAccessibleRetry() {
        var retries = 0
        compose.setContent {
            ZcashTheme {
                StyledExchangeBalance(
                    zatoshi = Zatoshi(0),
                    state = ExchangeRateState.Data(isLoading = false, onRefresh = { retries++ }),
                )
            }
        }
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.tooltip_exchangeRate_title)).assertIsDisplayed()
        val label = context.getString(co.electriccoin.zcash.ui.design.R.string.currencyConversion_refreshAction)
        compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun unavailableRateKeepsTheFiatDraftAndShowsAnExplicitZecAction() {
        var actions = 0
        compose.setContent {
            ZcashTheme {
                RequestAmountView(
                    RequestState.Amount(
                        request = Request(
                            amountState = AmountState("1000.00", RequestCurrency.FIAT, true),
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
        compose.onNodeWithText("1000.00", substring = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.request_fiat_rate_unavailable)).assertIsDisplayed()
        val startInZec = compose.onNodeWithText(context.getString(R.string.request_start_new_zec_amount))
        startInZec.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, actions) }
    }
}
