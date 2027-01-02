package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.runtime.Composable
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailState
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailView
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailHeaderState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState

/** Synthetic saved state with inert actions; production state transitions have JVM coverage. */
@Composable
internal fun IncomingSwapReviewScene(screen: String): Boolean {
    val examples = setOf(
        "incoming-underpaid-conflict", "incoming-underpaid", "incoming-underpaid-hidden", "incoming-partial-conflict",
        "incoming-refund", "incoming-refund-hidden", "incoming-refund-unknown", "incoming-refund-conflict",
        "incoming-provider-ids", "incoming-provider-failure", "outgoing-offline", "outgoing-hidden", "incoming-hidden",
        "incoming-short", "incoming-failed-refresh", "incoming-saved-pending", "incoming-saved-completed",
    )
    if (screen !in examples) return false
    val refund = screen.startsWith("incoming-refund")
    val unknown = screen == "incoming-refund-unknown"
    val withIds = screen == "incoming-provider-ids"
    val providerFailure = screen == "incoming-provider-failure" || withIds
    val outgoing = screen.startsWith("outgoing-")
    val short = screen == "incoming-short" || screen == "incoming-hidden"
    val underpaid = screen.startsWith("incoming-underpaid")
    val partial = screen == "incoming-partial-conflict"
    val conflict = partial || screen == "incoming-refund-conflict" || screen == "incoming-underpaid-conflict"
    val canRefresh = short || providerFailure || underpaid || conflict
    val failedRefresh = screen == "incoming-failed-refresh"
    val completed = screen == "incoming-saved-completed"
    val empty = TransactionDetailInfoRowState(stringRes(""), message = null)
    androidx.compose.runtime.CompositionLocalProvider(
        co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable provides !screen.endsWith("-hidden")
    ) {
        SwapDetailView(
            state = SwapDetailState(
                transactionHeader = TransactionDetailHeaderState(
                    title = stringRes(
                        when {
                            underpaid -> R.string.swapToZec_swapProcessing
                            refund -> R.string.swapAndPay_refundTitle
                            partial -> R.string.private_provider_output
                            outgoing || providerFailure -> R.string.swapAndPay_failedTitle
                            completed -> R.string.private_swap_saved_output
                            else -> R.string.swapAndPay_status_pendingDeposit
                        }
                    ),
                    amount = when {
                        unknown -> stringRes(R.string.private_swap_status_unavailable)
                        refund -> stringRes("0.00123456")
                        else -> stringRes(if (outgoing) "0.01" else "0.07799797")
                    },
                    ticker = when {
                        unknown -> ""
                        outgoing || refund -> "BTC"
                        else -> "ZEC"
                    },
                    icons = listOf(
                        imageRes(
                            when {
                                withIds -> co.electriccoin.zcash.ui.design.R.drawable.ic_token_ltc
                                outgoing -> co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec
                                else -> co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc
                            }
                        ),
                        imageRes(if (outgoing) R.drawable.ic_transaction_sent else R.drawable.ic_transaction_received),
                        imageRes(if (outgoing) co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc else co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                    ),
                ),
                quoteHeader = SwapQuoteHeaderState(null, null),
                status = TransactionDetailSwapStatusRowState(
                    title = stringRes(if (providerFailure) R.string.swapAndPay_status else R.string.private_swap_saved_status),
                    status = when {
                        underpaid -> SwapStatus.PROCESSING
                        refund -> SwapStatus.REFUNDED
                        partial -> SwapStatus.SUCCESS
                        outgoing || providerFailure -> SwapStatus.FAILED
                        short || failedRefresh -> SwapStatus.INCOMPLETE_DEPOSIT
                        completed -> SwapStatus.SUCCESS
                        else -> SwapStatus.PENDING
                    },
                    mode = if (outgoing) TransactionDetailSwapStatusRowState.Mode.SWAP_FROM_ZEC else TransactionDetailSwapStatusRowState.Mode.SWAP_INTO_ZEC,
                ),
                minimumDeposit = if (short) TransactionDetailInfoRowState(
                    stringRes(R.string.private_minimum_deposit), stringRes("0.0995 BTC").withStyle()
                ) else null,
                refresh = if (canRefresh) ButtonState(stringRes(R.string.private_refresh_swap)) else null,
                depositTo = if (outgoing) null else if (canRefresh) TransactionDetailInfoRowState(
                    stringRes(R.string.private_past_deposit),
                    co.electriccoin.zcash.ui.design.util.stringResByAddress(
                        "demo0123456789012345678901234567890123456789", co.electriccoin.zcash.ui.design.util.Ellipsize.NONE
                    ),
                    trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                    onClick = {}
                ) else TransactionDetailInfoRowState(
                    stringRes(R.string.swapToZec_depositTo), stringRes("Sample deposit").withStyle()
                ),
                recipient = empty,
                outputDetail = empty,
                maxSlippage = empty,
                timestamp = TransactionDetailInfoRowState(
                    stringRes(when {
                        withIds -> R.string.private_swap_provider_update
                        completed -> R.string.private_swap_dated_report
                        else -> R.string.private_swap_saved_update
                    }),
                    stringRes("20 November 2026, 12:00").withStyle()
                ),
                refundWarning = if (conflict) {
                    co.electriccoin.zcash.ui.common.mapper.refundConflictMessage()
                } else null,
                message = if (underpaid) {
                    co.electriccoin.zcash.ui.common.mapper.payoutComparison(
                        java.math.BigDecimal("0.07799797"), java.math.BigDecimal("0.07799798"), "ZEC"
                    )
                } else if (providerFailure) {
                    co.electriccoin.zcash.ui.design.component.ZashiMessageState(
                        title = stringRes(R.string.swapAndPay_failedTitle),
                        text = co.electriccoin.zcash.ui.design.util.styledStringResource(R.string.swapAndPay_failedMsg),
                        type = co.electriccoin.zcash.ui.design.component.ZashiMessageState.Type.ERROR,
                    )
                } else if (failedRefresh) {
                    co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper().getMessage(
                        null, refreshFailed = true, savedStatus = SwapStatus.INCOMPLETE_DEPOSIT,
                    )
                } else if (short) co.electriccoin.zcash.ui.design.component.ZashiMessageState(
                    title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
                    text = co.electriccoin.zcash.ui.design.util.styledStringResource(
                        R.string.transaction_detail_info_incomplete_deposit_message,
                        co.electriccoin.zcash.ui.design.util.StyledStringStyle(),
                        stringRes("0.0994 BTC").withStyle(),
                        stringRes("0.0001 BTC").withStyle(),
                    ),
                    hiddenText = co.electriccoin.zcash.ui.design.util.styledStringResource(R.string.incomplete_deposit_check_status),
                    type = co.electriccoin.zcash.ui.design.component.ZashiMessageState.Type.WARNING
                ) else null,
                errorFooter = null,
                infoFooter = if (canRefresh) null else stringRes(R.string.private_swap_refresh_unavailable),
                primaryButton = ButtonState(
                    text = stringRes(
                        if (canRefresh) R.string.errorPage_action_contactSupport
                        else co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain
                    ),
                    onClick = {}, style = ButtonStyle.SECONDARY,
                ),
                offlineSupport = if (outgoing || failedRefresh) ButtonState(
                    text = stringRes(R.string.errorPage_action_contactSupport), style = ButtonStyle.TERTIARY,
                ) else null,
                onBack = {},
                explorerLinks = if (withIds) listOf(
                    co.electriccoin.zcash.ui.screen.transactiondetail.TransactionExplorerLink(
                        stringRes(R.string.private_explorer_deposit, stringRes("Litecoin")),
                        "ab".repeat(32), onOpen = null, onCopy = {},
                    )
                ) else emptyList(),
                showLiveDetails = partial || refund && !unknown,
            ),
            appBarState = null,
        )
    }
    return true
}
