package co.electriccoin.zcash.ui.common.model.migration

import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.R as DesignR

data class MigrationTransferFailureState(
    val message: StringResource,
    // Null when the failure isn't safely resubmittable (e.g. a non-retryable SubmitResult) — the
    // shared bottom sheet omits the Retry button entirely in that case rather than silently
    // wiring it to mean "go back".
    val onRetry: (() -> Unit)?,
    val onDismiss: () -> Unit,
    val checkActivity: (() -> Unit)? = null,
)

fun migrationFailureMessage(result: TransferResult, offerRetry: Boolean = false): StringResource =
    when (result) {
        is TransferResult.NetworkError -> if (offerRetry && result.retryable) {
            stringRes(DesignR.string.migrationFailureMessage_networkError)
        } else {
            stringRes(DesignR.string.private_migration_check_status)
        }
        TransferResult.InvalidNote -> stringRes(DesignR.string.migrationFailureMessage_invalidNote)
        TransferResult.Expired -> stringRes(DesignR.string.migrationFailureMessage_expired)
        is TransferResult.Success -> error("migrationFailureMessage called with a Success result")
    }
