package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.KeepScreenOnSyncSessionProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import co.electriccoin.zcash.spackle.Twig
import java.io.IOException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/**
 * Hardware and view-only imports restart the engine before showing Keep Open.
 * A scan on that engine may finish before confirmation. An initial SYNCED alone
 * does not prove the imported account was scanned.
 */
class ObserveKeepScreenOnSyncSessionUseCase(
    private val synchronizerProvider: SynchronizerProvider,
    private val keepScreenOnSyncSessionProvider: KeepScreenOnSyncSessionProvider,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend operator fun invoke() {
        var syncingSeenOn: Synchronizer? = null
        synchronizerProvider.synchronizer
            .flatMapLatest { synchronizer ->
                synchronizer?.status?.map { status -> synchronizer to status } ?: flowOf(null to null)
            }.combine(keepScreenOnSyncSessionProvider.observe()) { (synchronizer, status), isSessionActive ->
                Triple(synchronizer, status, isSessionActive)
            }.collect { (synchronizer, status, isSessionActive) ->
                when {
                    synchronizer == null || synchronizerProvider.isAwaitingReplacement(synchronizer) -> {
                        syncingSeenOn = null
                    }

                    status == Synchronizer.Status.SYNCING -> {
                        syncingSeenOn = synchronizer
                    }

                    status == Synchronizer.Status.SYNCED && syncingSeenOn === synchronizer -> {
                        if (isSessionActive == true) clearCurrentSession(synchronizer)
                    }
                }
            }
    }

    private suspend fun clearCurrentSession(engine: Synchronizer) {
        if (!synchronizerProvider.isCurrentSynchronizer(engine)) return
        try {
            keepScreenOnSyncSessionProvider.clear()
        } catch (_: IOException) {
            Twig.warn { "Could not clear keep-screen-on session" }
        }
    }
}
