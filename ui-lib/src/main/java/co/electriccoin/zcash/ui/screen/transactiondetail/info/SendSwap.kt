package co.electriccoin.zcash.ui.screen.transactiondetail.info

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.screen.transactiondetail.SwapTransactionIds
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionExplorerLink
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiHorizontalDivider
import co.electriccoin.zcash.ui.design.component.ZashiMessage
import co.electriccoin.zcash.ui.design.component.ZashiMessageState
import co.electriccoin.zcash.ui.design.component.ZashiSwapQuoteHeader
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoColumn
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoColumnState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoContainer
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionIdRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailRowHeader
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState

@Composable
fun SendSwap(
    state: SendSwapState,
    modifier: Modifier = Modifier,
    links: List<TransactionExplorerLink> = emptyList(),
) {
    Column(
        modifier = modifier
    ) {
        var isExpanded by rememberSaveable { mutableStateOf(false) }
        val message = state.statusMessage
        SwapSummary(state.status, state.quoteHeader, message, state.refundWarning)
        TransactionDetailRowHeader(
            title = stringRes(R.string.transactionHistory_details),
            isExpanded = isExpanded,
            onButtonClick = { isExpanded = !isExpanded }
        )
        Spacer(8.dp)
        TransactionDetailInfoContainer {
            TransactionDetailSwapStatusRow(
                modifier = Modifier.fillMaxWidth(),
                state =
                    TransactionDetailSwapStatusRowState(
                        title = stringRes(
                            if (state.isSavedStatus) R.string.private_swap_saved_status else R.string.swapAndPay_status
                        ),
                        status = state.status,
                        pendingLabel = state.pendingLabel,
                    )
            )
            LinkedRefundRow(state)
            if (state.depositAddress != null) {
                ZashiHorizontalDivider(thickness = 2.dp)
                TransactionDetailInfoRow(
                    modifier = Modifier.fillMaxWidth(),
                    state =
                        TransactionDetailInfoRowState(
                            title = stringRes(co.electriccoin.zcash.ui.design.R.string.private_past_deposit),
                            message = state.depositAddress,
                        ),
                    stacked = true,
                )
            }
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(expandFrom = Alignment.Top),
                exit = shrinkVertically(shrinkTowards = Alignment.Top)
            ) {
                Column {
                    if (state.showQuoteInDetails && state.quoteHeader.from != null) {
                        ZashiSwapQuoteHeader(state.quoteHeader)
                    }
                    SwapTransactionIds(links)
                    if (state.status != SwapStatus.REFUNDED && state.recipientAddress != null) {
                        ZashiHorizontalDivider(thickness = 2.dp)
                        TransactionDetailInfoRow(
                            stacked = true,
                            modifier = Modifier.fillMaxWidth(),
                            state =
                                TransactionDetailInfoRowState(
                                    title = stringRes(R.string.swapAndPay_recipient),
                                    message = state.recipientAddress,
                                    trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                                    onClick = state.onRecipientAddressClick
                                )
                        )
                    }
                    ZashiHorizontalDivider(thickness = 2.dp)
                    TransactionIdRow(state.transactionId, state.onTransactionIdClick)
                    ZashiHorizontalDivider(thickness = 2.dp)
                    TransactionDetailInfoRow(
                        selectableValue = true,
                        stacked = true,
                        modifier = Modifier.fillMaxWidth(),
                        state =
                            TransactionDetailInfoRowState(
                                title = stringRes(R.string.private_wallet_transaction_fee),
                                message = state.totalFees?.withStyle(),
                            )
                    )
                    ZashiHorizontalDivider(thickness = 2.dp)
                    CompositionLocalProvider(LocalBalancesAvailable provides true) {
                        TransactionDetailInfoRow(
                            modifier = Modifier.fillMaxWidth(),
                            state =
                                TransactionDetailInfoRowState(
                                    title =
                                        if (state.isSlippageRealized) {
                                            stringRes(R.string.swapAndPay_executedSlippage)
                                        } else {
                                            stringRes(R.string.swapAndPay_maxSlippageTitle)
                                        },
                                    message = state.maxSlippage?.withStyle(),
                                )
                        )
                    }
                    ZashiHorizontalDivider(thickness = 2.dp)
                    TransactionDetailInfoRow(
                        selectableValue = true,
                        stacked = true,
                        modifier = Modifier.fillMaxWidth(),
                        state =
                            TransactionDetailInfoRowState(
                                title = stringRes(R.string.transactionHistory_timestamp),
                                message = state.completedTimestamp.withStyle(),
                            )
                    )
                }
            }
            if (state.note != null) {
                ZashiHorizontalDivider(thickness = 2.dp)
                TransactionDetailInfoColumn(
                    modifier = Modifier.fillMaxWidth(),
                    state =
                        TransactionDetailInfoColumnState(
                            title = stringRes(R.string.annotation_title),
                            message = state.note,
                            onClick = null
                        )
                )
            }
        }
        message?.takeUnless { state.refundWarning != null || state.status.warningFirst(it) }?.let {
            Spacer(8.dp)
            ZashiMessage(it)
        }
        if (isExpanded || state.refundWarning != null) {
            state.diagnostics?.let {
                Spacer(8.dp)
                ZashiButton(state = it, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LinkedRefundRow(state: SendSwapState) {
    if (state.refundedAmount != null || state.status == SwapStatus.REFUNDED) {
        ZashiHorizontalDivider(thickness = 2.dp)
        TransactionDetailInfoRow(
            selectableValue = state.refundedAmount != null,
            stacked = true,
            modifier = Modifier.fillMaxWidth(),
            state = TransactionDetailInfoRowState(
                title = stringRes(R.string.swapAndPay_refundedAmount),
                message = (state.refundedAmount
                    ?: stringRes(R.string.private_swap_status_unavailable)).withStyle(),
            )
        )
    }
}

// A quote cannot establish how much arrived. Keep the warning visible above the saved details.
internal fun SwapStatus?.warningFirst(message: ZashiMessageState?) = when (this) {
    SwapStatus.INCOMPLETE_DEPOSIT -> true
    SwapStatus.REFUNDED, SwapStatus.SUCCESS -> message?.type == ZashiMessageState.Type.ERROR
    SwapStatus.PROCESSING -> message?.type == ZashiMessageState.Type.WARNING
    else -> false
}

internal fun SwapStatus?.quoteInDetails(message: ZashiMessageState?) =
    this == SwapStatus.REFUNDED || warningFirst(message)

@Composable
internal fun ColumnScope.SwapSummary(
    status: SwapStatus?,
    quote: SwapQuoteHeaderState?,
    message: ZashiMessageState?,
    refundWarning: ZashiMessageState?,
) {
    refundWarning?.let {
        ZashiMessage(it)
        Spacer(16.dp)
    }
    if (refundWarning != null || status.warningFirst(message)) {
        message?.let {
            ZashiMessage(it)
            Spacer(16.dp)
        }
    } else if (!status.quoteInDetails(message) && quote != null) {
        ZashiSwapQuoteHeader(state = quote)
        Spacer(20.dp)
    }
}

@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        BlankSurface {
            SendSwap(
                state =
                    SendSwapState(
                        status = SwapStatus.REFUNDED,
                        message = ZashiMessageState.preview,
                        quoteHeader = SwapQuoteHeaderState(from = null, to = null),
                        depositAddress = stringResByAddress(value = "Address"),
                        totalFees = null,
                        recipientAddress = null,
                        transactionId = stringRes("Transaction ID"),
                        refundedAmount = stringRes("Refunded amount"),
                        onTransactionIdClick = {},
                        onRecipientAddressClick = {},
                        maxSlippage = null,
                        note = stringRes("None"),
                        isSlippageRealized = false,
                        isPending = false,
                        completedTimestamp = stringRes("Completed"),
                    ),
            )
        }
    }
