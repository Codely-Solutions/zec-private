package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType

// ZIP 321 1.0.2 can reject SDK-issued PQ addresses before its recipient callback can accept them.
// Only handle an exact address and amount here. Any additional field needs the full URI parser.
private val plainRequest = Regex("zcash:([a-zA-Z0-9]+)[?]amount=([0-9]{1,8}(?:[.][0-9]{1,8})?)")
private const val ZEC_DECIMALS = 8

internal class PublicPayment(val address: String, val amount: java.math.BigDecimal) {
    val zatoshi = Zatoshi(amount.movePointRight(ZEC_DECIMALS).longValueExact())
}

internal suspend fun Synchronizer.plainPqPayment(uri: String): PublicPayment? {
    val (address, value) = plainRequest.matchEntire(uri)?.destructured ?: return null
    return if (validateAddress(address) == AddressType.Unified && isTPQAddress(address)) {
        PublicPayment(address, value.toBigDecimal())
    } else {
        null
    }
}
