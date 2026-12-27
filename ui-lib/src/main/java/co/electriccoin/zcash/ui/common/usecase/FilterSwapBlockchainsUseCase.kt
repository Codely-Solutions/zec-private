package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.design.util.getString

class FilterSwapBlockchainsUseCase(
    private val context: Context,
    private val simpleSwapAssetProvider: SimpleSwapAssetProvider,
) {
    // Saving an address does not require a provider quote or a current market price.
    private val networks by lazy {
        simpleSwapAssetProvider.getCuratedSwapAssets()
            .map { it.blockchain }
            .filterNot { it.chainTicker.equals("zec", ignoreCase = true) }
            .distinctBy { it.chainTicker.lowercase() }
            .sortedBy { it.chainTicker }
    }

    operator fun invoke(text: String): List<SwapBlockchain> {
        val query = text.trim()
        if (query.isEmpty()) return networks
        return buildSet {
            addAll(networks.filter { it.chainTicker.startsWith(query, ignoreCase = true) })
            addAll(networks.filter { it.chainTicker.contains(query, ignoreCase = true) })
            addAll(networks.filter { it.chainName.getString(context).startsWith(query, ignoreCase = true) })
            addAll(networks.filter { it.chainName.getString(context).contains(query, ignoreCase = true) })
        }.toList()
    }
}
