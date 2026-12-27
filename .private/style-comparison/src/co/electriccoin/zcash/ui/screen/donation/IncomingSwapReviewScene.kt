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
    if (screen !in setOf("incoming-hidden", "incoming-short", "incoming-saved-pending", "incoming-saved-completed")) return false
    val short = screen == "incoming-short" || screen == "incoming-hidden"
    val completed = screen == "incoming-saved-completed"
    val empty = TransactionDetailInfoRowState(stringRes(""), message = null)
    androidx.compose.runtime.CompositionLocalProvider(
        co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable provides (screen != "incoming-hidden")
    ) {
        SwapDetailView(
            state = SwapDetailState(
                transactionHeader = TransactionDetailHeaderState(
                    title = stringRes(if (completed) R.string.private_swap_saved_output else R.string.swapAndPay_status_pendingDeposit),
                    amount = stringRes("0.07799797"),
                    icons = listOf(
                        imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc),
                        imageRes(R.drawable.ic_transaction_received),
                        imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                    ),
                ),
                quoteHeader = SwapQuoteHeaderState(null, null),
                status = TransactionDetailSwapStatusRowState(
                    title = stringRes(R.string.private_swap_saved_status),
                    status = if (short) SwapStatus.INCOMPLETE_DEPOSIT else if (completed) SwapStatus.SUCCESS else SwapStatus.PENDING,
                    mode = TransactionDetailSwapStatusRowState.Mode.SWAP_INTO_ZEC,
                ),
                minimumDeposit = if (short) TransactionDetailInfoRowState(
                    stringRes(R.string.private_minimum_deposit), stringRes("0.0995 BTC").withStyle()
                ) else null,
                refresh = if (short) ButtonState(stringRes(R.string.private_refresh_swap)) else null,
                depositTo = if (short) TransactionDetailInfoRowState(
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
                totalFees = empty,
                maxSlippage = empty,
                timestamp = TransactionDetailInfoRowState(
                    stringRes(R.string.private_swap_saved_update), stringRes("20 November 2026, 12:00").withStyle()
                ),
                message = if (short) co.electriccoin.zcash.ui.design.component.ZashiMessageState(
                    title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
                    text = co.electriccoin.zcash.ui.design.util.styledStringResource(
                        R.string.transaction_detail_info_incomplete_deposit_message,
                        co.electriccoin.zcash.ui.design.util.StyledStringStyle(),
                        stringRes("0.0001 BTC").withStyle(), stringRes("12:00").withStyle(),
                    ),
                    hiddenText = co.electriccoin.zcash.ui.design.util.styledStringResource(R.string.incomplete_deposit_check_status),
                    type = co.electriccoin.zcash.ui.design.component.ZashiMessageState.Type.WARNING
                ) else null,
                errorFooter = null,
                infoFooter = if (short) null else stringRes(R.string.private_swap_refresh_unavailable),
                primaryButton = ButtonState(
                    text = stringRes(if (short) R.string.errorPage_action_contactSupport else co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                    onClick = {}, style = ButtonStyle.SECONDARY,
                ),
                onBack = {},
                showLiveDetails = false,
            ),
            appBarState = null,
        )
    }
    return true
}
