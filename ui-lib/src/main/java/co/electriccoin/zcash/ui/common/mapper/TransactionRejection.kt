package co.electriccoin.zcash.ui.common.mapper

import cash.z.ecc.android.sdk.model.SubmitRejection
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes

internal fun SubmitRejection.failureTitle() = stringRes(
    when (this) {
        SubmitRejection.EXPIRED -> R.string.rejected_expired
        SubmitRejection.TOO_LARGE -> R.string.rejected_too_large
        SubmitRejection.INVALID -> R.string.rejected_invalid
    }
)
