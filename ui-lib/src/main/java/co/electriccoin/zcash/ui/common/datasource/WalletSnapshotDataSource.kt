package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

interface WalletSnapshotDataSource {
    fun observe(): StateFlow<WalletSnapshot?>

    fun observeCurrentEngine(): Flow<WalletEngineSnapshot?>
}

data class WalletEngineSnapshot(val engine: Synchronizer, val snapshot: WalletSnapshot)

class WalletSnapshotDataSourceImpl(
    private val synchronizerProvider: SynchronizerProvider,
    walletRestoringStateProvider: WalletRestoringStateProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) : WalletSnapshotDataSource {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val engineSnapshots =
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
                    val updates: Flow<WalletEngineSnapshot?> = combine(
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
                        )
                    }.combine(blocksRemainingFlow) { snapshot, (blocksRemaining, behindSeconds) ->
                        WalletEngineSnapshot(
                            synchronizer,
                            snapshot.copy(blocksRemaining = blocksRemaining, behindSeconds = behindSeconds),
                        )
                    }
                    updates.onStart { emit(null) }
                }
            }.stateIn(scope, SharingStarted.Eagerly, null)

    private val flow =
        engineSnapshots.map { it?.snapshot }.retainWhileWalletExists(persistableWalletProvider)
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    override fun observe(): StateFlow<WalletSnapshot?> = flow

    private val currentEngineSnapshots =
        combine(engineSnapshots, synchronizerProvider.synchronizer, persistableWalletProvider.persistableWallet) {
                snapshot, engine, wallet ->
            snapshot?.takeIf {
                wallet != null && it.engine === engine && synchronizerProvider.isCurrentEngine(it.engine)
            }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    override fun observeCurrentEngine(): Flow<WalletEngineSnapshot?> = currentEngineSnapshots
}
