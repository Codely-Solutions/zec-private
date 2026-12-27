package co.electriccoin.zcash.ui.screen.accountlist

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.AlertDialogState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes

fun accountSelectionError(dismiss: () -> Unit, retry: () -> Unit) =
    AlertDialogState(
        title = stringRes(R.string.account_list_selection_error_title),
        text = stringRes(R.string.account_list_selection_error_message),
        confirmButtonState = ButtonState(
            text = stringRes(R.string.account_list_selection_retry),
            onClick = retry,
        ),
        dismissButtonState = ButtonState(
            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
            onClick = dismiss,
        ),
        onDismissRequest = dismiss,
    )
