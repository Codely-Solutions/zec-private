package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.BlockSpacing
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.retainWhileWalletExists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

interface WalletSnapshotDataSource {
    fun observe(): StateFlow<WalletSnapshot?>

    /** Unlike balance consumers, scan details must not retain a previous engine's completion. */
    val current: Flow<WalletSnapshot?>
}

class WalletSnapshotDataSourceImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val walletRestoringStateProvider: WalletRestoringStateProvider,
    persistableWalletProvider: PersistableWalletProvider,
) : WalletSnapshotDataSource {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @OptIn(ExperimentalCoroutinesApi::class)
    override val current: Flow<WalletSnapshot?> =
        synchronizerProvider
            .synchronizer
            .flatMapLatest { synchronizer ->
                if (synchronizer == null) {
                    flowOf(null)
                } else {
                    val blocksRemainingFlow =
                        combine(
                            synchronizer.networkHeight,
                            synchronizer.fullyScannedHeight,
                        ) { networkHeight, fullyScannedHeight ->
                            if (networkHeight != null && fullyScannedHeight != null) {
                                val blocks = (networkHeight.value - fullyScannedHeight.value).coerceAtLeast(0L)
                                val seconds =
                                    BlockSpacing.targetSecondsBetween(
                                        synchronizer.network,
                                        fullyScannedHeight,
                                        networkHeight
                                    )
                                blocks to seconds
                            } else {
                                -1L to -1L
                            }
                        }
                    combine(
                        synchronizer.status,
                        synchronizer.progress,
                        synchronizerProvider.error,
                        synchronizer.areFundsSpendable,
                        walletRestoringStateProvider.observe()
                    ) { status, progress, error, isSpendable, restoringState ->
                        WalletSnapshot(
                            status = status,
                            progress = progress,
                            synchronizerError = error,
                            isSpendable = isSpendable,
                            restoringState = restoringState,
                            isChainTipFresh = false,
                        )
                    }.combine(blocksRemainingFlow) { snapshot, (blocksRemaining, behindSeconds) ->
                        snapshot.copy(blocksRemaining = blocksRemaining, behindSeconds = behindSeconds)
                    }.combine(synchronizer.isChainTipFresh) { snapshot, fresh ->
                        snapshot.copy(isChainTipFresh = fresh)
                            .takeIf { synchronizerProvider.isCurrentSynchronizer(synchronizer) }
                    }.onStart { emit(null) }
                }
            }

    val flow =
        current.retainWhileWalletExists(persistableWalletProvider) { it.copy(isChainTipFresh = false) }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    override fun observe(): StateFlow<WalletSnapshot?> = flow
}
