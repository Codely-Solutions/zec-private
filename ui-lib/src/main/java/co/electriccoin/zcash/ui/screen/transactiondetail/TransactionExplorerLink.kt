package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.TransactionExplorer
import co.electriccoin.zcash.ui.common.usecase.DetailedTransactionData
import co.electriccoin.zcash.ui.design.component.ExternalLinkRow
import co.electriccoin.zcash.ui.design.component.ZashiHorizontalDivider
import co.electriccoin.zcash.ui.design.util.stringResByTransactionId
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.ExternalUrl

data class TransactionExplorerLink(
    val label: StringResource,
    val transactionId: String,
    val onOpen: (() -> Unit)?,
    val onCopy: (() -> Unit)? = null,
)

internal fun NavigationRouter.createExplorerLinks(
    data: DetailedTransactionData,
    copy: ((String) -> () -> Unit)? = null,
): List<TransactionExplorerLink> {
    val testnet = co.electriccoin.zcash.ui.common.model.VersionInfo.NETWORK ==
        cash.z.ecc.android.sdk.model.ZcashNetwork.Testnet
    val deposit = explorerLinks(
        chain = "zec",
        ids = listOf(data.transaction.id.txIdString()),
        label = stringRes(
            if (data.swap == null) R.string.private_explorer_transaction else R.string.private_explorer_zec_deposit
        ),
        testnet = testnet,
        router = this,
        copy = copy,
    )
    val status = data.swap?.status ?: return deposit
    val otherOriginTransactions = explorerLinks(
        chain = status.originAsset.blockchain.chainTicker,
        ids = status.originTransactionIds.filterNot {
            it.equals(data.transaction.id.txIdString(), ignoreCase = true)
        },
        label = stringRes(R.string.private_explorer_deposit, status.originAsset.chainName),
        testnet = testnet,
        router = this,
        copy = copy,
    )
    return deposit + otherOriginTransactions + explorerLinks(
        chain = status.destinationAsset.blockchain.chainTicker,
        ids = status.destinationTransactionIds,
        label = stringRes(R.string.private_explorer_destination, status.destinationAsset.chainName),
        testnet = testnet,
        router = this,
        copy = copy,
    )
}

fun explorerLinks(
    chain: String,
    ids: List<String>,
    label: StringResource,
    testnet: Boolean,
    router: NavigationRouter,
    copy: ((String) -> () -> Unit)? = null,
): List<TransactionExplorerLink> = ids.filter { it.isNotBlank() }.distinct().map { id ->
    val open = TransactionExplorer.url(chain, id, testnet)?.let { url ->
        { router.forward(ExternalUrl(url)) }
    }
    val onCopy = if (open == null && copy != null && TransactionExplorer.canCopy(chain, id)) {
        copy(id)
    } else {
        null
    }
    TransactionExplorerLink(label, id, open, onCopy)
}

@Composable
internal fun SwapTransactionIds(links: List<TransactionExplorerLink>) {
    links.filter { it.onCopy != null }.distinctBy { it.label to it.transactionId }
        .groupBy { it.label }.forEach { (label, transactions) ->
            transactions.forEachIndexed { index, link ->
                val title = if (transactions.size == 1) {
                    stringRes(R.string.private_copy_chain_id, label)
                } else {
                    stringRes(R.string.private_copy_chain_id_numbered, label, index + 1)
                }
                ZashiHorizontalDivider()
                TransactionDetailInfoRow(
                    state = TransactionDetailInfoRowState(
                        title = title,
                        message = stringResByTransactionId(link.transactionId, abbreviated = true).withStyle(),
                        trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                        onClick = link.onCopy,
                    ),
                    stacked = true,
                )
            }
        }
}

@Composable
fun TransactionExplorerLinks(links: List<TransactionExplorerLink>) {
    val destinations = links.filter { it.onOpen != null }.distinctBy { it.label to it.transactionId }
    if (destinations.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        destinations.groupBy { it.label }.forEach { (label, transactions) ->
            transactions.forEachIndexed { index, link ->
                val title = if (transactions.size == 1) {
                    stringRes(R.string.private_view_in_explorer, label)
                } else {
                    stringRes(R.string.private_view_in_explorer_numbered, label, index + 1)
                }
                ExternalLinkRow(label = title.getValue(), onClick = checkNotNull(link.onOpen))
            }
        }
    }
}
