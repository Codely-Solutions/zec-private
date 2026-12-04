package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import co.electriccoin.zcash.ui.stageResultFrom
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException

class OnUserSavedWalletBackupUseCase(
    private val navigationRouter: NavigationRouter,
    private val walletBackupFlagStorageProvider: WalletBackupFlagStorageProvider,
    private val walletWrites: WalletWriteAccess,
    private val appAccess: AppAccessSession,
    private val error: NavigateToErrorUseCase,
) {
    internal fun capture(sourceEntryId: String?, ownsConfirmation: () -> Boolean): (() -> Boolean)? {
        val ownsVisit = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: return null
        val generation = walletWrites.token()
        return { ownsVisit() && walletWrites.permits(generation) && ownsConfirmation() }
    }

    internal suspend operator fun invoke(sourceEntryId: String?, permits: () -> Boolean) {
        if (!permits()) return
        val caller = currentCoroutineContext()
        val generation = walletWrites.token()
        val saved = runCatchingRecoverable {
            walletWrites.write(generation) {
                withContext(NonCancellable) {
                    walletBackupFlagStorageProvider.markBackedUpIfAllowed {
                        caller.isActive && walletWrites.permits(generation) && permits()
                    }
                }
            } == true
        }.getOrElse {
            error.showFrom(
                sourceEntryId,
                ErrorArgs.General(IOException("Could not save the backup confirmation.")),
                isStillAllowed = permits,
            )
            return
        }
        if (saved) navigationRouter.stageResultFrom(sourceEntryId, permits) { NavigationCommand.BackToRoot }
    }
}
