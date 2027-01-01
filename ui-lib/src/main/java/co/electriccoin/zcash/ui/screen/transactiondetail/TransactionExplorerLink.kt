package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.TransactionExplorer
import co.electriccoin.zcash.ui.common.usecase.DetailedTransactionData
import co.electriccoin.zcash.ui.design.component.ExternalLinkRow
import co.electriccoin.zcash.ui.design.component.ZashiInfoText
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.component.ZashiHorizontalDivider
import co.electriccoin.zcash.ui.design.util.stringResByTransactionId
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionIdRow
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
    // The wallet transaction already has a copy row on the receipt.
    val deposit = explorerLinks(
        chain = "zec",
        ids = listOf(data.transaction.id.txIdString()),
        label = stringRes(
            if (data.swap == null) R.string.private_explorer_transaction else R.string.private_explorer_zec_deposit
        ),
        testnet = testnet,
        router = this,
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
    val onCopy = if (copy != null && (open != null || TransactionExplorer.canCopy(chain, id))) {
        copy(id)
    } else {
        null
    }
    TransactionExplorerLink(label, id, open, onCopy)
}

@Composable
internal fun SwapTransactionIds(links: List<TransactionExplorerLink>) {
    if (!LocalBalancesAvailable.current) return
    links.filter { it.onCopy != null }.distinctBy { it.label to it.transactionId }
        .groupBy { it.label }.forEach { (label, transactions) ->
            transactions.forEachIndexed { index, link ->
                val title = if (transactions.size == 1) {
                    stringRes(R.string.private_copy_chain_id, label)
                } else {
                    stringRes(R.string.private_copy_chain_id_numbered, label, index + 1)
                }
                ZashiHorizontalDivider()
                TransactionIdRow(
                    id = stringResByTransactionId(link.transactionId, abbreviated = false),
                    onCopy = checkNotNull(link.onCopy),
                    title = title,
                )
            }
        }
}

@Composable
fun TransactionExplorerLinks(links: List<TransactionExplorerLink>) {
    if (!LocalBalancesAvailable.current) return
    val destinations = links.filter { it.onOpen != null }.distinctBy { it.label to it.transactionId }
    if (destinations.isEmpty()) return
    Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ZashiInfoText(
            text = stringResource(R.string.private_explorer_privacy),
            style = ZashiTypography.textSm,
            color = ZashiColors.Text.textSecondary
        )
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
