package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow

class ConfirmResyncUseCase(
    private val synchronizerProvider: SynchronizerProvider,
    private val isKeepScreenOnDuringRestoreProvider: IsKeepScreenOnDuringRestoreProvider,
    private val walletRestoringStateProvider: WalletRestoringStateProvider,
    private val navigationRouter: NavigationRouter
) {
    /** An outage can require a fresh engine even if the nearest safe height is still the tip.
     * Only a rewind to the requested height or earlier covers the requested range.
     */
    suspend operator fun invoke(blockHeight: BlockHeight): Boolean {
        val synchronizer = synchronizerProvider.getSynchronizer()
        val scanned = checkNotNull(synchronizer.fullyScannedHeight.value) { "No scanned height available" }
        check(blockHeight.value < scanned.value) { "Resync needs an earlier block" }
        val actual = checkNotNull(synchronizer.rewindToNearestHeight(blockHeight)) { "Wallet rewind failed" }
        check(synchronizerProvider.isCurrentSynchronizer(synchronizer)) { "Wallet changed during rewind" }
        val coversRequest = actual.value <= blockHeight.value
        if (coversRequest) walletRestoringStateProvider.store(WalletRestoringState.RESYNCING)
        synchronizerProvider.resetSynchronizer()
        if (!coversRequest) return false
        isKeepScreenOnDuringRestoreProvider.clear()
        navigationRouter.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC))
        return true
    }
}
