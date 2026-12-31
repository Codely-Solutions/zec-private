package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.isSame
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.design.util.getString

class FilterSwapAssetsUseCase(
    private val context: Context
) {
    operator fun invoke(
        assets: SwapAssetsData,
        latestUsedAssets: Set<SimpleSwapAsset>?,
        text: String,
        onlyChainTicker: String?,
    ): SwapAssetsData {
        val catalog = assets.data ?: return assets
        val query = text.trim()
        val available = catalog.filter {
            onlyChainTicker == null || it.chainTicker.equals(onlyChainTicker, ignoreCase = true)
        }
        val ordered = if (query.isEmpty()) available else available.sortedBy { it.tokenTicker.replace("$", "") }
        val ranked = ordered.reorderByTrending().reorderByLatestAssets(latestUsedAssets)
        return assets.copy(data = if (query.isEmpty()) ranked else ranked.search(query))
    }

    private fun List<SwapAsset>.search(query: String): List<SwapAsset> {
        // Match every word on the same row. Preserve the order of recent assets within each rank.
        val words = query.split(WORD_BREAK)
        val matches = mapNotNull { asset ->
            val fields = listOf(
                asset.tokenTicker, asset.tokenName.getString(context),
                asset.chainTicker, asset.chainName.getString(context),
            )
            if (words.all { word -> fields.any { it.contains(word, ignoreCase = true) } }) {
                asset to fields.matchRank(query)
            } else {
                null
            }
        }
        return matches.sortedBy { it.second }.map { it.first }
    }

    // Prefer a ticker to a name, then the network. Within a field prefer a prefix to a substring.
    private fun List<String>.matchRank(query: String): Int {
        forEachIndexed { index, field ->
            val start = field.indexOf(query, ignoreCase = true)
            if (start >= 0) return index * 2 + if (start == 0) 0 else 1
        }
        return size * 2
    }

    private fun List<SwapAsset>.reorderByTrending(): List<SwapAsset> {
        val mutable = this.toMutableList()
        listOfNotNull(
            find { it.isSame("btc", "btc") },
            find { it.isSame("eth", "eth") },
            find { it.isSame("sol", "sol") },
            find { it.isSame("usdc", "eth") },
            find { it.isSame("usdt", "eth") },
            find { it.isSame("usdc", "arb") },
            find { it.isSame("usdc", "sol") },
            find { it.isSame("usdt", "sol") },
            find { it.isSame("usdt", "bsc") },
            find { it.isSame("usdt", "tron") },
            find { it.isSame("usdc", "sui") },
            find { it.isSame("usdc", "base") },
        ).forEachIndexed { index, asset -> mutable.move(asset, index) }
        return mutable.toList()
    }

    @Suppress("ReturnCount")
    private fun List<SwapAsset>.reorderByLatestAssets(simpleAssets: Set<SimpleSwapAsset>?): List<SwapAsset> {
        if (simpleAssets.isNullOrEmpty()) return this

        val foundSwapAssets =
            simpleAssets
                .mapNotNull { latest ->
                    this.find { asset ->
                        asset.tokenTicker.equals(latest.tokenTicker, ignoreCase = true) &&
                            asset.chainTicker.equals(latest.chainTicker, ignoreCase = true)
                    }
                }.distinct()

        if (foundSwapAssets.isEmpty()) return this
        val mutable = this.toMutableList()
        foundSwapAssets.forEachIndexed { index, asset -> mutable.move(asset, index) }
        return mutable.toList()
    }

    private fun MutableList<SwapAsset>.move(asset: SwapAsset, index: Int) {
        remove(asset)
        add(index, asset)
    }
}

private val WORD_BREAK = Regex("[\\s\\p{Z}]+")
