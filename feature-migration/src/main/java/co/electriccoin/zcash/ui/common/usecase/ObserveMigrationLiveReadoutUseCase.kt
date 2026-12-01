package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.MigrationLiveReadout
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.readUnreconciledLiveReadout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlin.time.Duration.Companion.seconds

/**
 * The shared shape for every screen-level display-only migration readout: replays
 * [MigrationTransferStateRepository]'s per-account cache (published by the live driver's own loop),
 * and falls back to one direct, mutex-free SDK read ([readUnreconciledLiveReadout]) whenever the
 * cache is still `null` for that account this session (before the driver's first publish, or if no
 * migration is `in_progress` for that account so the driver never runs at all).
 *
 * Extracted 2026-08-07 from two near-identical private implementations (Home banner, Progress
 * screen) that were at risk of drifting apart — no behavior change from either original. See
 * [MigrationTransferStateRepository]'s own kdoc for why the repository can legitimately stay `null`,
 * and [readUnreconciledLiveReadout]'s kdoc for why the fallback never takes
 * `MIGRATION_DB_ACCESS_MUTEX`.
 *
 * The internal ticker re-emits the readout on every beat even when the cached value hasn't changed,
 * so callers whose downstream rendering depends on wall-clock comparisons (e.g. "has this transfer's
 * due time now arrived") keep re-evaluating — a tick against a non-null cached value is a pure
 * re-emit (no extra SDK call); only a still-`null` cache re-reads the SDK on every tick.
 */
class ObserveMigrationLiveReadoutUseCase internal constructor(
    private val migrationTransferStateRepository: MigrationTransferStateRepository,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val readDispatcher: CoroutineDispatcher,
) {
    constructor(
        migrationTransferStateRepository: MigrationTransferStateRepository,
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    ) : this(migrationTransferStateRepository, getOrchardMigrationSdk, Dispatchers.Default)

    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(accountKeyId: String): Flow<MigrationLiveReadout?> {
        val observations = migrationTransferStateRepository.observe(accountKeyId)
        return observations.flatMapLatest { published ->
            recheckTicker().transform {
                val readout = published.readout ?: fetchFreshReadout(accountKeyId)
                if (observations.value == published) emit(readout)
            }
        }.buffer(0).flowOn(readDispatcher)
    }

    internal fun invalidate(accountKeyId: String) = migrationTransferStateRepository.clear(accountKeyId)

    private suspend fun fetchFreshReadout(accountKeyId: String): MigrationLiveReadout? =
        runCatching { getOrchardMigrationSdk(accountKeyId)?.readUnreconciledLiveReadout() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()

    private fun recheckTicker(): Flow<Unit> =
        flow {
            while (true) {
                emit(Unit)
                delay(RECHECK_INTERVAL)
            }
        }

    private companion object {
        val RECHECK_INTERVAL = 15.seconds
    }
}
