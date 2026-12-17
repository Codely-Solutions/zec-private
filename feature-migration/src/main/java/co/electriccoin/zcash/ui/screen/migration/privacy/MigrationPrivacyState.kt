package co.electriccoin.zcash.ui.screen.migration.privacy

import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.component.ModalBottomSheetState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.R as DesignR

data class MigrationPrivacyState(
    val body: StringResource,
    val checkbox: CheckboxState?,
    val confirmLabel: StringResource? = null,
    val onConfirm: () -> Unit,
    override val onBack: () -> Unit,
) : ModalBottomSheetState {
    val heading = checkbox?.title ?: stringRes(DesignR.string.migrationPrivacy_walletTorOff)
}
