package co.electriccoin.zcash.ui.common.wallet

import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Zatoshi
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

sealed interface ExchangeRateState {
    data class Data(
        val isLoading: Boolean = true,
        val isStale: Boolean = false,
        val isRefreshEnabled: Boolean = true,
        val currencyConversion: FiatCurrencyConversion? = null,
        val expectedCurrency: FiatCurrency = FiatCurrency.USD,
        val error: ExchangeRateError? = null,
        val onRefresh: () -> Unit,
    ) : ExchangeRateState

    data object OptIn : ExchangeRateState

    data object OptedOut : ExchangeRateState
}

internal fun ExchangeRateState.failedAlternativeCurrency(): FiatCurrency? =
    (this as? ExchangeRateState.Data)?.takeIf { it.error != null && it.expectedCurrency != FiatCurrency.USD }
        ?.expectedCurrency

enum class ExchangeRateError {
    /** CMC responded successfully but the quote was missing, or no CMC key is configured. */
    CMC_EXCHANGE_RATE_UNAVAILABLE,

    /** Could not reach/parse CMC: DNS failure, timeout, 4xx (404, auth) or 5xx server error. */
    CMC_SERVER_CONNECTION_ERROR,
}

internal val EXCHANGE_RATE_MAX_AGE = 15.minutes

fun ExchangeRateState.usableConversion(): FiatCurrencyConversion? {
    val rate = this as? ExchangeRateState.Data ?: return null
    return rate.currencyConversion?.takeIf {
        val age = Clock.System.now() - it.timestamp
        it.fiatCurrency == rate.expectedCurrency && it.priceOfZec.isFinite() &&
            it.priceOfZec > 0 && !rate.isStale && age >= Duration.ZERO && age < EXCHANGE_RATE_MAX_AGE
    }
}

fun FiatCurrencyConversion.fiatFor(zec: BigDecimal): BigDecimal = zec.multiply(priceOfZec.toBigDecimal())

// Compare at the same precision as the wallet's displayed fiat values.
internal fun FiatCurrencyConversion.lowerFiatEstimate(zec: BigDecimal, entered: BigDecimal): BigDecimal? {
    val estimate = fiatFor(zec).setScale(2, RoundingMode.HALF_EVEN)
    return estimate.takeIf { it < entered.setScale(2, RoundingMode.HALF_EVEN) }
}

internal fun FiatCurrencyConversion.zatoshiFor(fiat: BigDecimal): Zatoshi? {
    // Check the exact value before truncating. BigDecimal.toLong() can wrap into a valid amount.
    val scaled = fiat.multiply(Zatoshi.ZATOSHI_PER_ZEC.toBigDecimal())
    val price = priceOfZec.toBigDecimal()
    if (scaled.signum() < 0 || scaled > price.multiply(Zatoshi.MAX_INCLUSIVE.toBigDecimal())) return null
    return Zatoshi(scaled.divide(price, 0, RoundingMode.DOWN).longValueExact())
}
