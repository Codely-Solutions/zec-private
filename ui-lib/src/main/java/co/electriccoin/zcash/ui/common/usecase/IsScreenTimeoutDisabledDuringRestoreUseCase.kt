package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.KeepScreenOnSyncSessionProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/**
 * Recovery uses its persisted phase, so a late confirmation cannot arm a future sync.
 * Account imports use a separate session. Disconnecting or stopping releases the display.
 */
class IsScreenTimeoutDisabledDuringRestoreUseCase(
    private val walletRepository: WalletRepository,
    private val isKeepScreenOnDuringRestoreProvider: IsKeepScreenOnDuringRestoreProvider,
    private val keepScreenOnSyncSessionProvider: KeepScreenOnSyncSessionProvider,
    private val synchronizerProvider: SynchronizerProvider,
) {
    fun observe(): Flow<Boolean> =
        combine(
            walletRepository.walletRestoringState,
            isKeepScreenOnDuringRestoreProvider.observe(),
            keepScreenOnSyncSessionProvider.observe(),
            observeStatus(),
        ) { restoringState, isKeepScreenOnDuringRestore, isSessionActive, status ->
            val isRequested =
                isSessionActive == true ||
                    (isKeepScreenOnDuringRestore == true && restoringState in KEEP_OPEN_STATES)
            isRequested && status !in RELEASING_STATUSES
        }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeStatus(): Flow<Synchronizer.Status?> =
        synchronizerProvider.synchronizer.flatMapLatest { it?.status ?: flowOf(null) }

    companion object {
        private val KEEP_OPEN_STATES = listOf(WalletRestoringState.RESTORING, WalletRestoringState.RESYNCING)

        private val RELEASING_STATUSES =
            listOf(Synchronizer.Status.SYNCED, Synchronizer.Status.DISCONNECTED, Synchronizer.Status.STOPPED)
    }
}
