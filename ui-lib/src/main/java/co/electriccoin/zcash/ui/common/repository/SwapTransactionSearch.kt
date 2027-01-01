package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.TransactionExplorer

private const val MAX_IDS_PER_CHAIN = 16

// Search only. A provider reference never establishes that a payment settled.
internal fun SwapQuoteStatus.reportedTransactionHashes(): List<String> =
    (originTransactionIds.hashes(originAsset.chainTicker) +
        destinationTransactionIds.hashes(destinationAsset.chainTicker)).distinct()

private fun List<String>.hashes(chain: String) =
    asSequence()
        .filter { TransactionExplorer.isTransactionId(chain, it) }
        .distinctBy(TransactionExplorer::normalizeId)
        .take(MAX_IDS_PER_CHAIN)
        .map(::swapTransactionHash)
        .toList()

internal fun swapTransactionHash(id: String) =
    paymentRecipientHash("swap-transaction/" + TransactionExplorer.normalizeId(id))
