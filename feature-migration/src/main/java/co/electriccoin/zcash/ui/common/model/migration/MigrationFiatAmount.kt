package co.electriccoin.zcash.ui.common.model.migration

import cash.z.ecc.android.sdk.ext.convertZatoshiToZec
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import java.math.BigDecimal
import java.math.MathContext

internal fun migrationFiatAmount(zatoshi: Zatoshi, state: ExchangeRateState): StringResource? {
    val conversion = state.usableConversion() ?: return null
    return stringResByDynamicCurrencyNumber(
        amount = zatoshi.convertZatoshiToZec().multiply(BigDecimal(conversion.priceOfZec), MathContext.DECIMAL128),
        ticker = conversion.fiatCurrency.symbol,
    )
}
