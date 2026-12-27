package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.R as DesignR
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ModalBottomSheetState

data class SyncErrorState(
    val tryAgain: ButtonState,
    val switchServer: ButtonState,
    val torSettings: ButtonState?,
    val support: ButtonState,
    override val onBack: () -> Unit
) : ModalBottomSheetState {
    companion object {
        internal fun create(
            retry: () -> Unit,
            server: () -> Unit,
            tor: (() -> Unit)?,
            support: () -> Unit,
            back: () -> Unit,
        ) = SyncErrorState(
            tryAgain = action(DesignR.string.disconnectHWWallet_tryAgain, R.drawable.ic_sync_error_try_again, retry),
            switchServer = action(R.string.sync_error_switch_server, R.drawable.ic_sync_error_switch_server, server),
            torSettings = tor?.let {
                action(R.string.sync_error_tor_settings, R.drawable.ic_sync_error_disable_tor, it)
            },
            support = ButtonState(text = stringRes(R.string.sync_error_contact_support), onClick = support),
            onBack = back,
        )

        private fun action(
            @androidx.annotation.StringRes label: Int,
            @androidx.annotation.DrawableRes icon: Int,
            onClick: () -> Unit,
        ) = ButtonState(
            text = stringRes(label),
            icon = icon,
            trailingIcon = DesignR.drawable.ic_chevron_right,
            onClick = onClick,
        )
    }
}
