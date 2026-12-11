package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanFlow

class RescanQrUseCase(
    private val walletRepository: WalletRepository,
    private val navigationRouter: NavigationRouter,
) {
    operator fun invoke(entryId: String, walletRoutesAllowed: Boolean, isCurrent: () -> Boolean) =
        navigationRouter.navigateFromVisit(entryId, isCurrent) {
            if (walletRoutesAllowed && walletRepository.secretState.value == SecretState.READY) {
                NavigationCommand.Replace(listOf(ScanArgs(flow = ScanFlow.HOMEPAGE)))
            } else {
                NavigationCommand.Back
            }
        }
}
