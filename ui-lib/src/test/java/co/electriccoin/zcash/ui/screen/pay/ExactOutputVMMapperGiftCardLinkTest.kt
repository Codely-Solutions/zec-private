package co.electriccoin.zcash.ui.screen.pay

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.TextSelection
import co.electriccoin.zcash.ui.design.component.ZashiNumberTextFieldParser
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.withStyle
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
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A gift card link typed or pasted into the pay address field shows the gift card error and keeps the review button
 * disabled. So does a saved contact whose address is a gift card link.
 */
class ExactOutputVMMapperGiftCardLinkTest {
    private val mapper = ExactOutputVMMapper()

    /** An account that can spend any amount, so only the address decides whether the button is enabled. */
    private val account =
        mockk<WalletAccount> {
            every { canSpend(any()) } returns true
            every { loadedBalances } returns null
        }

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
    fun addressBookStillOpensWithValidOrIncompleteInput() {
        var picks = 0
        val actions = callbacks.copy(onAddressBookClick = { picks++ })
        for (address in listOf("0xde709f2102306220921060314715629080e2fb77", "0xde")) {
            mapper.createState(internalState(address = address), actions).abButton.onClick()
        }
        assertEquals(2, picks)
    }

    @Test
    fun giftCardLinkShowsErrorAndDisablesReview() {
        GiftCardSecretFixture.all.forEach { (name, link) ->
            val state = mapper.createState(internalState(address = link), callbacks)

            assertEquals(stringRes(R.string.swap_error_giftCardLink), state.address.error, name)
            assertFalse(state.primaryButton?.isEnabled ?: true, name)
        }
    }

    @Test
    fun ordinaryAddressKeepsReviewEnabled() {
        listOf("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu", "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4").forEach { address ->
            val state = mapper.createState(internalState(address = address), callbacks)

            assertNull(state.address.error, address)
            assertTrue(state.primaryButton?.isEnabled == true, address)
        }
    }

    @Test
    fun wrongNetworkShowsInlineErrorAndDisablesReview() {
        val state = mapper.createState(
            internalState(address = "0xde709f2102306220921060314715629080e2fb77"),
            callbacks
        )
        assertNotNull(state.address.error)
        assertFalse(state.primaryButton?.isEnabled ?: true)
    }

    @Test
    fun giftCardLinkContactDisablesReview() {
        GiftCardSecretFixture.all.forEach { (name, link) ->
            val contact =
                EnhancedABContact(
                    contact =
                        AddressBookContact(
                            name = "Card",
                            address = link,
                            lastUpdated = Instant.fromEpochMilliseconds(0),
                            chain = "btc"
                        ),
                    blockchain = SwapAssetTestFixture.blockchain("btc")
                )

            val state = mapper.createState(internalState(address = "", selectedABContact = contact), callbacks)
            assertNull(state.abContact?.address, name)

            assertFalse(state.primaryButton?.isEnabled ?: true, name)
        }
    }

    @Test
    fun tokenChangeCannotSilentlyRoundAnExactPayment() {
        val asset = SwapAssetTestFixture.asset(decimals = 6)
        fun mapped(value: String) = mapper.createState(
            internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu").copy(
                asset = asset,
                amount = NumberTextFieldInnerState.fromAmount(BigDecimal(value)),
            ),
            callbacks.copy(onRequestSwapQuoteClick = { _, _, _ -> error("Invalid payment requested") })
        )
        val invalid = mapped("0.0000019")
        assertNotNull(invalid.amountError)
        assertTrue(invalid.amount.isError)
        val button = assertNotNull(invalid.primaryButton)
        assertFalse(button.isEnabled)
        button.onClick()
        val exact = mapped("0.00000100")
        assertNull(exact.amountError)
        assertTrue(assertNotNull(exact.primaryButton).isEnabled)
    }

    @Test
    fun computedTokenInputMatchesRequestedAtomicAmount() {
        val asset = SwapAssetTestFixture.asset(usdPrice = nearBoundaryPrice, decimals = 8)
        val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal.ONE)
        val computed = mapper.createAmountInnerState(fiat, NumberTextFieldInnerState(), asset)
        val expected = BigDecimal("0.99999999")
        assertEquals(expected, computed.amount)
        assertEquals(
            stringResByNumber(expected, minDecimals = 0, includeGroupingSeparator = false),
            computed.innerTextFieldState.value
        )

        var requested: BigDecimal? = null
        val state = mapper.createState(
            internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu").copy(asset = asset, amount = computed,
                fiatAmount = fiat),
            callbacks.copy(onRequestSwapQuoteClick = { amount, _, _ -> requested = amount })
        )
        val review = assertNotNull(state.primaryButton)
        assertTrue(review.isEnabled)
        review.onClick()
        assertEquals(expected, requested)
    }

    @Test
    fun fiatEditUsesExactAtomicTokenAmount() {
        val asset = SwapAssetTestFixture.asset(usdPrice = nearBoundaryPrice, decimals = 6)
        var updated: NumberTextFieldInnerState? = null
        val state = mapper.createState(
            internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu").copy(asset = asset),
            callbacks.copy(onTextFieldChange = { amount, _, _ -> updated = amount })
        )
        state.amountFiat.onValueChange(NumberTextFieldInnerState.fromAmount(BigDecimal.ONE))
        val expected = BigDecimal("0.999999")
        assertEquals(expected, assertNotNull(updated).amount)
        assertEquals(
            stringResByNumber(expected, minDecimals = 0, includeGroupingSeparator = false),
            assertNotNull(updated).innerTextFieldState.value
        )
    }

    @Test
    fun deletingFractionalDigitsKeepsTheThousandsInBothPayInputs() {
        val amount = NumberTextFieldInnerState.fromAmount(BigDecimal("1234.56"))
        val asset = SwapCatalogTestFixture.externalAssets.single { it.assetId == "nep141:wrap.near" }
            .copy(usdPrice = BigDecimal.ONE)
        val fiat = mapper.createFiatAmountInnerState(amount, NumberTextFieldInnerState(), asset)
        for (field in listOf(amount, fiat)) {
            val text = field.innerTextFieldState.value.getString(mockk<android.content.Context>(), java.util.Locale.US)
            assertEquals("1234.56", text)
            val edited = ZashiNumberTextFieldParser.normalizeInput(text.dropLast(2))
            assertEquals(BigDecimal("1234"), ZashiNumberTextFieldParser.toBigDecimalOrNull(edited))
        }
    }

    @Test
    fun movingTheDerivedFiatCursorPreservesTheReviewedTokenAmount() {
        val token = BigDecimal("1.123456789012345678901234")
        val price = BigDecimal("5.123456789010")
        val asset = SwapCatalogTestFixture.externalAssets.single { it.assetId == "nep141:wrap.near" }
            .copy(usdPrice = price)
        var draft = internalState("fixture.near").copy(
            asset = asset,
            swapAssets = SwapAssetTestFixture.assetsData(data = listOf(asset)),
        )
        var requested: BigDecimal? = null
        val controls = callbacks.copy(
            onTextFieldChange = { amount, fiat, _ -> draft = draft.copy(amount = amount, fiatAmount = fiat) },
            onRequestSwapQuoteClick = { amount, _, _ -> requested = amount },
        )
        val typed = NumberTextFieldInnerState.fromAmount(token)
        val recomputed = mapper.createFiatAmountInnerState(typed, NumberTextFieldInnerState(), asset)
        assertEquals(token.multiply(price), recomputed.amount)
        mapper.createState(draft, controls).amount.onValueChange(typed)
        val before = draft.fiatAmount
        assertEquals(recomputed.amount, before.amount)

        // A cursor event from the previous render must not change the token quantity.
        val refreshed = asset.copy(usdPrice = price.multiply(BigDecimal("2")))
        draft = draft.copy(asset = refreshed, swapAssets = SwapAssetTestFixture.assetsData(data = listOf(refreshed)))
        val selectionOnly = before.copy(innerTextFieldState =
            before.innerTextFieldState.copy(selection = TextSelection.Start))
        mapper.createState(draft, controls).amountFiat.onValueChange(selectionOnly)
        assertEquals(TextSelection.Start, draft.fiatAmount.innerTextFieldState.selection)
        assertEquals(token, draft.amount.amount)

        val review = assertNotNull(mapper.createState(draft, controls).primaryButton)
        assertTrue(review.isEnabled)
        review.onClick()
        assertEquals(token, requested)
    }

    private val nearBoundaryPrice = BigDecimal("1.00000000000000000000000000000000000001")

    @Test
    fun invalidFiatEditClearsTheTokenWhileItsPriceIsUnavailable() {
        val asset = SwapAssetTestFixture.asset(usdPrice = null)
        var updated: NumberTextFieldInnerState? = null
        val state = mapper.createState(
            internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu").copy(asset = asset),
            callbacks.copy(onTextFieldChange = { amount, _, _ -> updated = amount }),
        )
        val invalid = state.amountFiat.innerState.let {
            it.copy(innerTextFieldState = it.innerTextFieldState.copy(value = stringRes(".")))
        }

        state.amountFiat.onValueChange(invalid)

        assertNull(assertNotNull(updated).amount)
    }

    @Test
    fun cachedAssetPreservesFiatUntilItsPriceArrives() {
        val live = SwapAssetTestFixture.asset(usdPrice = BigDecimal("2"))
        val cached = SwapAssetTestFixture.asset(usdPrice = null)
        val input = internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu").copy(asset = cached)
        val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal("50"))
        val waiting = input.copy(amount = mapper.createAmountInnerState(fiat, input.amount, cached), fiatAmount = fiat)
        val display = mapper.createState(waiting, callbacks)
        val missing = stringRes(co.electriccoin.zcash.ui.design.R.string.fiat_currency_conversion_rate_unavailable)
        assertEquals(missing.withStyle(), display.zecAmount)
        assertFalse(assertNotNull(display.primaryButton).isEnabled)
        val recovered = waiting.copy(
            amount = mapper.createAmountInnerState(fiat, waiting.amount, live),
            asset = live,
            swapAssets = SwapAssetTestFixture.assetsData(data = listOf(live)),
        )
        assertEquals(0, BigDecimal("25").compareTo(recovered.amount.amount))
        assertTrue(mapper.createState(recovered, callbacks).zecAmount != missing.withStyle())
    }

    @Test
    fun aZeroZecPriceCannotCrashCrossPayOrEnableReview() {
        val zero = SwapAssetTestFixture.asset("zec", "zec", usdPrice = BigDecimal("0.00"))
        val input = internalState("1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu")
        val state = input.copy(swapAssets = SwapAssetTestFixture.assetsData(zecAsset = zero))
        val missing = stringRes(co.electriccoin.zcash.ui.design.R.string.fiat_currency_conversion_rate_unavailable)
        val display = mapper.createState(state, callbacks)
        assertEquals(missing.withStyle(), display.zecAmount)
        assertFalse(assertNotNull(display.primaryButton).isEnabled)
        assertTrue(mapper.createState(input, callbacks).zecAmount != missing.withStyle())
    }

    private fun internalState(
        address: String,
        selectedABContact: EnhancedABContact? = null,
    ) = InternalStateImpl(
        address = address,
        selectedABContact = selectedABContact,
        asset = SwapAssetTestFixture.asset(),
        amount = NumberTextFieldInnerState.fromAmount(BigDecimal("1")),
        fiatAmount = NumberTextFieldInnerState(),
        slippage = DEFAULT_SLIPPAGE,
        isRequestingQuote = false,
        account = account,
        swapAssets = SwapAssetTestFixture.assetsData(),
        isEphemeralAddressLocked = false
    )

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
