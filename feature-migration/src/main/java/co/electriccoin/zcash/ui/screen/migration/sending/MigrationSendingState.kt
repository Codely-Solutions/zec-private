package co.electriccoin.zcash.ui.screen.migration.sending

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.R as DesignR

data class MigrationSendingState(
    val failureSheet: MigrationTransferFailureState? = null,
    val onBack: () -> Unit = {},
    val canGoBack: Boolean = false,
)

internal fun unknownSubmissionState(onOpenProgress: () -> Unit) = LceError.BottomSheet(
    ZashiConfirmationState(
        icon = R.drawable.ic_reset_zashi_warning,
        title = stringRes(DesignR.string.migrationSending_statusUnknownTitle),
        message = stringRes(DesignR.string.migrationSending_statusUnknownMessage),
        primaryAction = ButtonState(
            text = stringRes(DesignR.string.migration_common_progressTitle),
            onClick = onOpenProgress,
        ),
        onBack = onOpenProgress,
    ),
)
