package co.electriccoin.zcash.ui.screen.send

import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.hasInvalidFiatInput
import co.electriccoin.zcash.ui.screen.send.model.invalidZecValue
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class SendFiatAmountTest {
    private val rate = ExchangeRateState.Data(
        isLoading = false,
        currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
        onRefresh = {}
    )

    @Test
    fun fiatAmountsCannotWrapOrExceedTheSupplyBeforeRounding() {
        for (input in listOf("18446744073809.551616", "2100000000.00000001", "9".repeat(80))) {
            for (round in listOf(true, false)) {
                assertIs<AmountState.Invalid>(AmountState.newFromFiat(input, false, rate, round))
            }
        }
        val limit = AmountState.newFromFiat("2100000000", false, rate)
        assertEquals(Zatoshi(Zatoshi.MAX_INCLUSIVE), assertIs<AmountState.Valid>(limit).zatoshi)
    }

    @Test
    fun theQuotedDecimalPriceBuysExactlyOneZecForSendAndDonation() {
        val quote = rate.copy(currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.2, FiatCurrency.USD))
        for (round in listOf(true, false)) {
            val amount = assertIs<AmountState.Valid>(AmountState.newFromFiat("100.20", false, quote, round))
            assertEquals(Zatoshi(100_000_000), amount.zatoshi)
            assertFalse(amount.rounded)
        }
    }

    @Test
    fun malformedPastesAndSubZatoshiAmountsCannotProceed() {
        listOf("0.0.1", "1,,234", "1.2,3", "1 2.34", "0.00 001").forEach { value ->
            assertIs<AmountState.Invalid>(AmountState.newFromZec(value, "", false, rate))
            assertIs<AmountState.Invalid>(AmountState.newFromFiat(value, false, rate))
        }
        listOf("0.000000009", "1.000000001", "21000000.00000001").forEach { value ->
            assertIs<AmountState.Invalid>(AmountState.newFromZec(value, "", false, rate))
        }
        val exact = AmountState.newFromZec("0,000000010", "", false, rate)
        assertEquals(Zatoshi(1), assertIs<AmountState.Valid>(exact).zatoshi)
    }

    @Test
    fun publicZeroClearsTheZecFieldEvenAfterRecalculation() {
        val positive = assertIs<AmountState.Valid>(AmountState.newFromFiat("100", true, rate))
        assertEquals(Zatoshi(100_000_000), positive.zatoshi)
        val invalid = assertIs<AmountState.Invalid>(AmountState.newFromFiat("0", true, rate))
        assertEquals(stringRes(""), invalid.value)
        assertEquals(stringRes("0"), invalid.fiatValue)
        assertEquals(AmountField.FIAT, invalid.lastFieldChangedByUser)
        assertTrue(invalid.hasInvalidFiatInput(rate))
        assertFalse(invalid.hasInvalidFiatInput(rate.copy(isStale = true)))
        assertFalse(positive.hasInvalidFiatInput(rate))
        assertFalse(AmountState.newFromFiat("", true, rate).hasInvalidFiatInput(rate))
        assertEquals(invalid, AmountState.newFromFiat("0", true, rate.copy()))
    }

    @Test
    fun editingZecCannotRetainAnEarlierConversion() {
        val stale = rate.copy(isStale = true)
        for (unavailable in listOf(stale, stale.copy(isLoading = true), rate.copy(currencyConversion = null))) {
            val edited = assertIs<AmountState.Valid>(AmountState.newFromZec("2", "100", true, unavailable))
            assertEquals(stringRes(""), edited.fiatValue)
            assertEquals(Zatoshi(200_000_000), edited.zatoshi)
            val fiatEdit = AmountState.newFromZec("1", "100", true, unavailable, AmountField.FIAT, "USD")
            assertEquals(stringRes("100"), fiatEdit.fiatValue)
        }
        val zero = assertIs<AmountState.Invalid>(AmountState.newFromZec("0", "100", true, rate))
        assertEquals(stringRes(""), zero.fiatValue)
        assertFalse(AmountState.newFromZec("2", "", true, rate).fiatValue.isEmpty())
    }

    @Test
    fun unavailableOrWrongCurrencyCannotPriceAnEditablePayment() {
        val expired = FiatCurrencyConversion(Clock.System.now() - 16.minutes, 100.0, FiatCurrency.USD)
        val unavailable = listOf(
            rate.copy(currencyConversion = expired),
            rate.copy(
                currencyConversion = FiatCurrencyConversion(Clock.System.now() + 60.minutes, 100.0, FiatCurrency.USD)
            ),
            rate.copy(isStale = true),
            rate.copy(expectedCurrency = FiatCurrency("EUR")),
        )
        for (invalid in unavailable) {
            val fiat = assertIs<AmountState.Invalid>(AmountState.newFromFiat("50", false, invalid))
            assertEquals(stringRes("50"), fiat.fiatValue)
            assertEquals(stringRes(""), fiat.value)
            assertFalse(fiat.hasInvalidFiatInput(invalid))
            assertEquals(stringRes(""), AmountState.newFromZec("1", "100", false, invalid).fiatValue)
        }
        assertIs<AmountState.Valid>(AmountState.newFromFiat("50", false, rate))
    }

    @Test
    fun sendValidatesTheRoundedAmountBeforeReviewAndLeavesDonationsExact() {
        val quote = rate.copy(currencyConversion = FiatCurrencyConversion(Clock.System.now(), 400.0, FiatCurrency.USD))
        for (public in listOf(true, false)) {
            assertIs<AmountState.Invalid>(AmountState.newFromFiat("0.01", public, quote))
            val valid = assertIs<AmountState.Valid>(AmountState.newFromFiat("0.03", public, quote))
            assertEquals(Zatoshi(5_000), valid.zatoshi)
        }
        assertIs<AmountState.Valid>(AmountState.newFromFiat("0", false, quote))
        val donation = AmountState.newFromFiat("0.01", false, quote, roundForSend = false)
        assertEquals(Zatoshi(2_500), assertIs<AmountState.Valid>(donation).zatoshi)
        val exact = AmountState.newFromZec("0.000025", "", true, quote)
        assertEquals(Zatoshi(2_500), assertIs<AmountState.Valid>(exact).zatoshi)
    }

    @Test
    fun restoreDropsLegacyZecOnlyForAnInvalidFiatEdit() {
        assertEquals(stringRes(""), AmountField.FIAT.invalidZecValue("2"))
        assertEquals(stringRes("0"), AmountField.ZEC.invalidZecValue("0"))
    }

    @Test
    fun missingConversionRetainsOnlyTheFiatInputUntilRecovery() {
        val invalid = assertIs<AmountState.Invalid>(AmountState.newFromFiat("50", false, ExchangeRateState.OptedOut))
        assertEquals(stringRes(""), invalid.value)
        assertEquals(stringRes("50"), invalid.fiatValue)
        assertFalse(invalid.hasInvalidFiatInput(rate.copy(currencyConversion = null)))
        val recovered = assertIs<AmountState.Valid>(AmountState.newFromFiat("50", false, rate))
        assertEquals(Zatoshi(50_000_000), recovered.zatoshi)
    }
}
