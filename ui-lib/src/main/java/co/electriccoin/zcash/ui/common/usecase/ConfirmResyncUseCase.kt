package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ConfirmResyncUseCase(
    private val synchronizerProvider: SynchronizerProvider,
    private val isKeepScreenOnDuringRestoreProvider: IsKeepScreenOnDuringRestoreProvider,
    private val walletRestoringStateProvider: WalletRestoringStateProvider,
    private val navigationRouter: NavigationRouter,
    private val access: WalletWriteAccess,
) {
    /** An outage can require a fresh engine even if the nearest safe height is still the tip.
     * Only a rewind to the requested height or earlier covers the requested range.
     */
    suspend operator fun invoke(blockHeight: BlockHeight): Boolean {
        val owner = access.token()
        val synchronizer = synchronizerProvider.getSynchronizer()
        fun current() = access.permits(owner) && synchronizerProvider.isCurrentSynchronizer(synchronizer) &&
            !synchronizerProvider.isAwaitingReplacement(synchronizer)
        val scanned = checkNotNull(synchronizer.fullyScannedHeight.value) { "No scanned height available" }
        check(blockHeight.value < scanned.value) { "Resync needs an earlier block" }
        val covered = access.withSdkRecovery(owner) {
            check(current()) { "Wallet changed before rewind" }
            val actual = checkNotNull(synchronizer.rewindToNearestHeight(blockHeight)) { "Wallet rewind failed" }
            val coversRequest = actual.value <= blockHeight.value
            // Completion uses the same write lock. Retire the engine before it can clear RESYNCING.
            withContext(NonCancellable) {
                access.write(owner) {
                    check(current()) { "Wallet changed during rewind" }
                    synchronizerProvider.resetSynchronizer()
                    if (coversRequest) {
                        walletRestoringStateProvider.store(WalletRestoringState.RESYNCING)
                        isKeepScreenOnDuringRestoreProvider.clear()
                    }
                    coversRequest
                }
            }
        }
        currentCoroutineContext().ensureActive()
        check(covered != null && access.permits(owner)) { "Wallet changed during rewind" }
        if (!covered) return false
        navigationRouter.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC))
        return true
    }
}
