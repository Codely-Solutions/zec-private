package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.spackle.Twig
import java.io.IOException
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletRestoringState.NONE
import co.electriccoin.zcash.ui.common.model.WalletRestoringState.RESTORING
import co.electriccoin.zcash.ui.common.model.WalletRestoringState.RESYNCING
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

interface WalletSnapshotRepository {
    fun init()
}

class WalletSnapshotRepositoryImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val walletRestoringStateProvider: WalletRestoringStateProvider,
    private val access: WalletWriteAccess,
) : WalletSnapshotRepository {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    override fun init() {
        scope.launch { observeCompletion() }
    }

    internal suspend fun observeCompletion() {
        synchronizerProvider.synchronizer.combine(access.admissionChanges) { engine, _ -> engine }
            .collectLatest { engine ->
                val owner = access.token()
                if (engine == null || !access.permits(owner)) return@collectLatest
                // A stopped SDK can report SYNCED before the wallet summary catches up.
                combine(
                    engine.status,
                    engine.networkHeight,
                    engine.fullyScannedHeight,
                    engine.isChainTipFresh,
                    walletRestoringStateProvider.observe(),
                ) { status, tip, scanned, fresh, state ->
                    val caughtUp = tip != null && scanned != null && scanned >= tip
                    state.takeIf { fresh && status == Synchronizer.Status.SYNCED && caughtUp }
                }.collect { state ->
                    if (state == RESTORING || state == RESYNCING || state == NONE) {
                        try {
                            finishRestore(engine, owner, state)
                        } catch (_: IOException) {
                            Twig.warn { "Could not persist sync completion" }
                        }
                    }
                }
            }
    }

    private suspend fun finishRestore(engine: Synchronizer, owner: Long, state: WalletRestoringState) {
        access.write(owner) {
            if (walletRestoringStateProvider.get() != state || engine.status.first() != Synchronizer.Status.SYNCED) {
                return@write
            }
            val tip = engine.networkHeight.value ?: return@write
            val scanned = engine.fullyScannedHeight.value ?: return@write
            val caughtUp = engine.isChainTipFresh.value && scanned >= tip
            if (caughtUp && synchronizerProvider.isCurrentSynchronizer(engine) &&
                !synchronizerProvider.isAwaitingReplacement(engine)
            ) {
                walletRestoringStateProvider.store(WalletRestoringState.SYNCING)
            }
        }
    }
}
