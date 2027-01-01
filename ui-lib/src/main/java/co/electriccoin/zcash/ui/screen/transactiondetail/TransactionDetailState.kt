package co.electriccoin.zcash.ui.screen.transactiondetail

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailInfoState

data class TransactionDetailState(
    val onBack: () -> Unit,
    val bookmarkButton: IconButtonState?,
    val header: TransactionDetailHeaderState,
    val info: TransactionDetailInfoState?,
    val errorFooter: ErrorFooter?,
    val infoFooter: StringResource?,
    val primaryButton: ButtonState?,
    val explorerLinks: List<TransactionExplorerLink> = emptyList(),
    val secondaryButton: ButtonState?,
    val unreadMemoOwner: TransactionNoteOwner? = null,
    val receiptRefresh: ReceiptRefresh? = null,
)

data class ReceiptRefresh(val notice: StringResource, val button: ButtonState)

data class ErrorFooter(
    val title: StringResource,
    val subtitle: StringResource,
)

internal fun TransactionDetailState.withDetailRetry(retry: () -> Unit) = copy(
    infoFooter = stringRes(
        if (info == null) R.string.transaction_details_delayed else R.string.transaction_records_missing
    ),
    primaryButton = ButtonState(text = stringRes(R.string.transaction_retry_details), onClick = retry),
)
