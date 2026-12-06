package co.electriccoin.zcash.ui.screen.scan.thirdparty

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.usecase.RescanQrUseCase
import co.electriccoin.zcash.ui.walletScreenActionChanges
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ThirdPartyScanViewModel(
    private val rescanQr: RescanQrUseCase,
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String,
    private val walletRoutesAllowed: Boolean,
) : ViewModel() {
    val state = navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess)
        .map { captureState() }
        .stateIn(viewModel = this, initialValue = captureState())

    private fun captureState(): ThirdPartyScanState {
        val canAct = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: { false }
        return ThirdPartyScanState(
            onScanClick = {
                if (canAct()) viewModelScope.launch { rescanQr(sourceEntryId, walletRoutesAllowed, canAct) }
            },
            onBack = {
                if (canAct()) viewModelScope.launch {
                    navigationRouter.commitFrom(sourceEntryId, canAct) { NavigationCommand.Back }
                }
            },
        )
    }
}
