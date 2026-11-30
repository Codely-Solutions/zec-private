package co.electriccoin.zcash.ui.screen.connectledger.openapp

import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothRequest
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerErrorSheetState

data class LedgerOpenAppState(
    /**
     * Continue, loading and disabled while the Ledger is being asked to open the Zcash app; otherwise
     * it asks again, or repeats the sheet's primary action after a failure.
     */
    val primaryButton: ButtonState,
    val errorSheet: LedgerErrorSheetState?,
    val permissionRequest: LedgerBluetoothRequest?,
    val enableBluetoothRequest: LedgerBluetoothRequest?,
    val onBack: () -> Unit,
) {
    companion object {
        val preview =
            LedgerOpenAppState(
                primaryButton = ButtonState(stringRes("Continue")),
                errorSheet = null,
                permissionRequest = null,
                enableBluetoothRequest = null,
                onBack = {},
            )

        val previewOpening =
            preview.copy(
                primaryButton =
                    ButtonState(
                        text = stringRes("Continue"),
                        isEnabled = false,
                        isLoading = true,
                    ),
            )

        private val declinedTitle = stringRes("Open the Zcash App")

        private val declinedMessage =
            stringRes("You declined opening the Zcash app on your Ledger. Try again and confirm it on the device.")

        val previewDeclined =
            preview.copy(
                errorSheet =
                    LedgerErrorSheetState.preview.copy(
                        title = declinedTitle,
                        message = declinedMessage,
                    ),
            )
    }
}
