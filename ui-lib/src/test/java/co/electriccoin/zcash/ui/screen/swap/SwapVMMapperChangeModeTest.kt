package co.electriccoin.zcash.ui.screen.swap

import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.SwapDirection
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.util.asPrivacySensitive
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The swap direction toggle is offered only for an account with spend authority: a view-only account may only swap
 * into ZEC, and while the selected account is still loading the toggle stays hidden rather than flashing in.
 */
class SwapVMMapperChangeModeTest {
    private val mapper = SwapVMMapper()

    @BeforeTest
    fun setUp() {
        mockkObject(FiatCurrency.USD)
        every { FiatCurrency.USD.symbol } returns "$"
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(FiatCurrency.USD)
    }

    @Test
    fun spendableAccountShowsChangeModeButton() {
        val state = mapper.createState(internalState(account(isSpendable = true)), callbacks)

        val button = assertNotNull(state.changeModeButton)
        assertEquals(R.drawable.ic_swap_change_mode, button.icon)
        assertEquals(stringRes(R.string.swap_send_zec), button.contentDescription)
        assertEquals(stringRes(R.string.swap_help_action), state.swapInfoButton.contentDescription)
        assertTrue(state.amountTextField.enterFiat)

        val other = internalState(account(isSpendable = true)).copy(
            swapDirection = SwapDirection.SWAP_FROM_ZEC,
            currencyType = CurrencyType.FIAT,
        )
        val next = mapper.createState(other, callbacks)
        assertEquals(stringRes(R.string.swap_receive_zec), assertNotNull(next.changeModeButton).contentDescription)
        assertFalse(next.amountTextField.enterFiat)
    }

    @Test
    fun viewOnlyAccountHidesChangeModeButton() {
        val state = mapper.createState(internalState(account(isSpendable = false)), callbacks)

        assertNull(state.changeModeButton)
        assertEquals(SwapState.AddressLocation.TOP, state.addressLocation)
    }

    @Test
    fun unloadedAccountHidesChangeModeButton() {
        val state = mapper.createState(internalState(account = null), callbacks)

        assertNull(state.changeModeButton)
    }

    @Test
    fun excessTokenDigitsBlockQuotesAndCurrencySwitchesInBothDirections() {
        val controls = callbacks.copy(
            onSwapCurrencyTypeClick = { error("Converted invalid amount") },
            onRequestSwapQuoteClick = { _, _, _ -> error("Quoted invalid amount") },
        )
        for (direction in SwapDirection.entries) {
            val draft = internalState(account(isSpendable = true)).copy(
                amountTextState = NumberTextFieldInnerState.fromAmount(BigDecimal("0.010000009")),
                addressText = btcAddress,
                swapDirection = direction,
            )
            val screen = mapper.createState(draft, controls)
            assertNotNull(screen.amountTextField.error)
            assertFalse(screen.amountTextField.isSwapChangeEnabled)
            screen.amountTextField.onSwapChange()
            val button = assertNotNull(screen.primaryButton)
            assertFalse(button.isEnabled)
            button.onClick()
            val corrected = draft.copy(
                amountTextState = NumberTextFieldInnerState.fromAmount(BigDecimal("0.010000000")),
            )
            assertTrue(assertNotNull(mapper.createState(corrected, callbacks).primaryButton).isEnabled)
        }
    }

    @Test
    fun fiatQuoteFloorsExactTokenAmountInBothDirections() {
        val price = BigDecimal("1.00000000000000000000000000000000000001")
        val asset = SwapAssetTestFixture.asset(usdPrice = price, decimals = 8)
        val zec = SwapAssetTestFixture.asset(tokenTicker = "zec", chainTicker = "zec", usdPrice = price)
        val requested = mutableListOf<BigDecimal>()
        val quoteCallbacks = callbacks.copy(onRequestSwapQuoteClick = { amount, _, _ -> requested += amount })
        SwapDirection.entries.forEach { direction ->
            val input = internalState(account(isSpendable = true)).copy(
                swapAsset = asset,
                swapAssets = SwapAssetTestFixture.assetsData(data = listOf(asset), zecAsset = zec),
                currencyType = CurrencyType.FIAT,
                swapDirection = direction,
                addressText = btcAddress,
            )
            val button = assertNotNull(mapper.createState(input, quoteCallbacks).primaryButton)
            assertTrue(button.isEnabled, direction.name)
            button.onClick()
        }
        assertEquals(listOf(BigDecimal("0.99999999"), BigDecimal("0.99999999")), requested)
    }

    @Test
    fun switchingToFiatWithoutEditingPreservesTheQuotedTokenAmount() {
        val token = BigDecimal("1.123456789012345678901234")
        val exactAsset = SwapCatalogTestFixture.externalAssets.single { it.assetId == "nep141:wrap.near" }
        for (price in listOf(BigDecimal("5.123456789010"), BigDecimal("9.123456789064"))) {
            val asset = exactAsset.copy(usdPrice = price)
            val tokenDraft = internalState(account(isSpendable = true)).copy(
                swapAsset = asset,
                swapAssets = SwapAssetTestFixture.assetsData(data = listOf(asset)),
                amountTextState = NumberTextFieldInnerState.fromAmount(token),
                addressText = "fixture.near",
            )
            var switchedAmount: BigDecimal? = null
            var requested: BigDecimal? = null
            val controls = callbacks.copy(
                onSwapCurrencyTypeClick = { switchedAmount = it },
                onRequestSwapQuoteClick = { amount, _, _ -> requested = amount },
            )
            mapper.createState(tokenDraft, controls).amountTextField.onSwapChange()
            val fiatDraft = tokenDraft.copy(
                currencyType = CurrencyType.FIAT,
                amountTextState = NumberTextFieldInnerState.fromAmount(assertNotNull(switchedAmount)),
            )
            val fiatView = mapper.createState(fiatDraft, controls)
            val quote = assertNotNull(fiatView.primaryButton)
            assertTrue(quote.isEnabled)
            quote.onClick()
            assertEquals(token, requested)
            fiatView.amountTextField.onSwapChange()
            assertEquals(token, switchedAmount)
        }
    }

    @Test
    fun absentDollarPriceFallsBackToTheMaskedSpendableZecBalance() {
        val spendable = Zatoshi(100_000_000)
        val wallet = account(isSpendable = true)
        val balances = mockk<co.electriccoin.zcash.ui.common.model.LoadedAccountBalances> {
            every { paymentBalance } returns spendable
        }
        every { wallet.loadedBalances } returns balances
        val input = internalState(wallet).copy(
            currencyType = CurrencyType.FIAT,
            swapDirection = SwapDirection.SWAP_FROM_ZEC,
            swapAssets = SwapAssetTestFixture.assetsData(zecAsset = null),
        )
        val button = assertNotNull(mapper.createState(input, callbacks).amountTextField.max)
        assertTrue(button.isEnabled)
        val busy = mapper.createState(input.copy(isRequestingQuote = true), callbacks)
        assertFalse(assertNotNull(busy.amountTextField.max).isEnabled)
        val label = button.text
        assertEquals(stringRes(R.string.swapAndPay_max, stringRes(spendable).asPrivacySensitive()), label)
    }

    @Test
    fun unavailablePricesCannotEraseAnEnteredAmountWhenSwitchingUnits() {
        val missing = stringRes(co.electriccoin.zcash.ui.design.R.string.fiat_currency_conversion_rate_unavailable)
        val controls = callbacks.copy(onSwapCurrencyTypeClick = { error("Draft lost") })
        for (direction in SwapDirection.entries) {
            for (unit in CurrencyType.entries) {
                val input = internalState(account(isSpendable = true)).copy(
                    swapDirection = direction,
                    currencyType = unit,
                    swapAsset = SwapAssetTestFixture.asset(usdPrice = null),
                    swapAssets = SwapAssetTestFixture.assetsData(zecAsset = null),
                )
                val display = mapper.createState(input, controls)
                assertFalse(display.amountTextField.isSwapChangeEnabled)
                display.amountTextField.onSwapChange()
                assertEquals(missing, display.amountTextField.secondaryText)
                assertEquals(missing, display.amountText.text)
                val blank = input.copy(amountTextState = NumberTextFieldInnerState())
                assertTrue(mapper.createState(blank, controls).amountTextField.isSwapChangeEnabled)
            }
        }
    }

    @Test
    fun fiatBelowOneAtomicUnitCannotRequestAQuote() {
        val input = internalState(account(isSpendable = true)).copy(
            currencyType = CurrencyType.FIAT,
            amountTextState = NumberTextFieldInnerState.fromAmount(BigDecimal("0.00001")),
            addressText = btcAddress,
        )
        val screen = mapper.createState(input, callbacks.copy(
            onRequestSwapQuoteClick = { _, _, _ -> error("Sub-atomic fiat requested a quote") }
        ))
        val button = assertNotNull(screen.primaryButton)
        assertFalse(button.isEnabled)
        button.onClick()
    }

    @Test
    fun tokenInputKeepsItsExactAmount() {
        val amount = BigDecimal("0.01234567")
        val input = internalState(account(isSpendable = true)).copy(
            amountTextState = NumberTextFieldInnerState.fromAmount(amount),
            addressText = btcAddress,
        )
        var requested: BigDecimal? = null
        val screen = mapper.createState(input, callbacks.copy(
            onRequestSwapQuoteClick = { value, _, _ -> requested = value }
        ))
        val button = assertNotNull(screen.primaryButton)
        assertTrue(button.isEnabled)
        button.onClick()
        assertEquals(amount, requested)
    }

    private val btcAddress = "1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu"

    private fun account(isSpendable: Boolean): WalletAccount =
        mockk {
            every { canSpend(any()) } returns true
            every { loadedBalances } returns null
            every { this@mockk.isSpendable } returns isSpendable
        }

    private fun internalState(account: WalletAccount?) =
        InternalStateImpl(
            account = account,
            swapAsset = SwapAssetTestFixture.asset(),
            currencyType = CurrencyType.TOKEN,
            amountTextState = NumberTextFieldInnerState.fromAmount(BigDecimal("1")),
            addressText = "",
            slippage = DEFAULT_SLIPPAGE,
            swapAssets = SwapAssetTestFixture.assetsData(),
            isRequestingQuote = false,
            selectedContact = null,
            swapDirection = SwapDirection.SWAP_INTO_ZEC,
            isEphemeralAddressLocked = false
        )

    private val callbacks =
        SwapStateCallbacks(
            onBack = {},
            onSwapInfoClick = {},
            onSwapAssetPickerClick = {},
            onSwapCurrencyTypeClick = {},
            onSlippageClick = {},
            onRequestSwapQuoteClick = { _, _, _ -> },
            onTryAgainClick = {},
            onAddressChange = {},
            onTextFieldChange = {},
            onQrCodeScannerClick = {},
            onAddressBookClick = {},
            onDeleteSelectedContactClick = {},
            onBalanceButtonClick = {},
            onChangeButtonClick = {},
            onAddressClick = {},
        )
}
