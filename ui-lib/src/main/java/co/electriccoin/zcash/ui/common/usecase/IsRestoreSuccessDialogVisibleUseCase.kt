package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import kotlinx.coroutines.flow.combine

class IsRestoreSuccessDialogVisibleUseCase(
    private val restoringState: WalletRestoringStateProvider,
    private val isKeepScreenOnDuringRestoreProvider: IsKeepScreenOnDuringRestoreProvider
) {
    fun observe() =
        combine(
            restoringState.observe(),
            isKeepScreenOnDuringRestoreProvider.observe()
        ) { walletRestoringState, isKeepScreenOnDuringRestore ->
            walletRestoringState == WalletRestoringState.RESTORING && isKeepScreenOnDuringRestore == null
        }
}
