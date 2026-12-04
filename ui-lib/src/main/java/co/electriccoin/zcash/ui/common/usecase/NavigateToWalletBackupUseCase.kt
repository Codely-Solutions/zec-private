package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.forwardFrom
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackup

class NavigateToWalletBackupUseCase(
    private val navigationRouter: NavigationRouter,
) {
    operator fun invoke(
        isOpenedFromSeedBackupInfo: Boolean,
        sourceEntryId: String? = null,
        isStillAllowed: () -> Boolean = { true },
    ) {
        navigationRouter.forwardFrom(sourceEntryId, isStillAllowed) {
            WalletBackup(isOpenedFromSeedBackupInfo = isOpenedFromSeedBackupInfo)
        }
    }
}
