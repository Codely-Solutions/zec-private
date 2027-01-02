package co.electriccoin.zcash.ui.screen.swap.detail

import co.electriccoin.zcash.ui.screen.transactiondetail.info.quoteInDetails
import co.electriccoin.zcash.ui.screen.transactiondetail.info.warningFirst
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.component.ZashiMessageState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.transactiondetail.ErrorFooter
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailHeaderState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState

data class SwapDetailState(
    val transactionHeader: TransactionDetailHeaderState,
    val quoteHeader: SwapQuoteHeaderState,
    val status: TransactionDetailSwapStatusRowState,
    val depositTo: TransactionDetailInfoRowState?,
    val recipient: TransactionDetailInfoRowState,
    val outputDetail: TransactionDetailInfoRowState,
    val maxSlippage: TransactionDetailInfoRowState,
    val timestamp: TransactionDetailInfoRowState,
    val message: ZashiMessageState?,
    val errorFooter: ErrorFooter?,
    val infoFooter: StringResource?,
    val primaryButton: ButtonState?,
    val onBack: () -> Unit,
    val explorerLinks: List<co.electriccoin.zcash.ui.screen.transactiondetail.TransactionExplorerLink> = emptyList(),
    val refundedAmount: TransactionDetailInfoRowState? = null,
    val donationBasisZec: String? = null,
    val minimumDeposit: TransactionDetailInfoRowState? = null,
    val originalDeadline: TransactionDetailInfoRowState? = null,
    val refundAddress: TransactionDetailInfoRowState? = null,
    val refresh: ButtonState? = null,
    val offlineSupport: ButtonState? = null,
    val showLiveDetails: Boolean = true,
    val refundWarning: ZashiMessageState? = null,
) {
    val refundConflict get() = refundWarning != null
    val showDiagnostics get() = refundConflict || (warningFirst && message?.type == ZashiMessageState.Type.ERROR)
    val warningFirst get() = refundConflict || status.status.warningFirst(message)
    val showQuoteInDetails get() = showLiveDetails && !showExchangePreview && quoteHeader.from != null
    val showExchangePreview get() = showLiveDetails && !refundConflict && !status.status.quoteInDetails(message)
}
