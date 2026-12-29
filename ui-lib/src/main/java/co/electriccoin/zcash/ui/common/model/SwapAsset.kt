package co.electriccoin.zcash.ui.common.model

import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import java.math.BigDecimal

interface SwapAsset {
    val tokenTicker: String
    val tokenName: StringResource
    val tokenIcon: ImageResource
    val usdPrice: BigDecimal?
    val assetId: String
    val decimals: Int
    val contractAddress: String? get() = null
    val blockchain: SwapBlockchain

    val chainTicker: String
        get() = blockchain.chainTicker

    val chainName: StringResource
        get() = blockchain.chainName

    val chainIcon: ImageResource
        get() = blockchain.chainIcon
}

fun SwapAsset.isSame(
    token: String,
    chain: String
): Boolean = tokenTicker.equals(token, true) && chainTicker.equals(chain, true)

/** The token and chain ticker of the ZEC asset, on both sides of the zec/zec pair. */
const val ZEC_TICKER = "zec"

val SwapAsset.isZCashAsset: Boolean
    get() = isSame(token = ZEC_TICKER, chain = ZEC_TICKER)

internal const val NATIVE_ZEC_DECIMALS = 8

internal val SwapAsset.hasNativeZecUnits: Boolean
    get() = isZCashAsset && decimals == NATIVE_ZEC_DECIMALS

/** A refresh can change prices and artwork without changing the units or destination. */
internal fun SwapAsset.matchesSelection(selected: SwapAsset): Boolean =
    assetId == selected.assetId && isSame(selected.tokenTicker, selected.chainTicker) &&
        decimals == selected.decimals && contractAddress == selected.contractAddress

internal fun List<SwapAsset>.resolveSelection(selected: SwapAsset): SwapAsset? =
    singleOrNull { it.assetId == selected.assetId }?.takeIf { it.matchesSelection(selected) }

internal fun BigDecimal.fitsAsset(asset: SwapAsset): Boolean = stripTrailingZeros().scale() <= asset.decimals
