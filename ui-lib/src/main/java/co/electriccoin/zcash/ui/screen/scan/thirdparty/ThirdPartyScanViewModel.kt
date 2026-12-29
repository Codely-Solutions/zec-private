package co.electriccoin.zcash.ui.screen.scan.thirdparty

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.RescanQrUseCase
import co.electriccoin.zcash.ui.navigateFromVisit

class ThirdPartyScanViewModel(
    private val rescanQr: RescanQrUseCase,
    private val navigationRouter: NavigationRouter,
    private val access: AppAccessSession,
) : ViewModel() {
    internal val grant = access.grant

    internal fun stateForVisit(
        entryId: String,
        walletRoutesAllowed: Boolean,
        visit: ScreenVisit?,
        grant: AppAccessSession.Grant?,
    ): ThirdPartyScanState {
        val permitted = { visit?.isCurrent() == true && access.permits(grant) }
        return ThirdPartyScanState(
            onScanClick = { if (permitted()) rescanQr(entryId, walletRoutesAllowed, permitted) },
            onBack = {
                if (permitted()) navigationRouter.navigateFromVisit(entryId, permitted) { NavigationCommand.Back }
            },
            walletRoutesAllowed = walletRoutesAllowed,
            actionsEnabled = permitted(),
        )
    }
}
