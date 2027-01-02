package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.migration.estimatedSecondsBetweenHeights
import co.electriccoin.zcash.ui.common.model.migration.rateReferenceHeight
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Arm the first background step after software or Keystone approval. Both paths supply the reviewed
 * account, SDK and engine. Restart sync for anchor retention before scheduling and leave expensive
 * proving to the worker so confirmation can return promptly.
 */
class FinalizeMigrationScheduleUseCase(
    private val migrationScheduler: MigrationScheduler,
    private val synchronizerProvider: SynchronizerProvider,
) {
    /** Wait outside the migration write locks, so Reset can proceed while a new engine prepares. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal suspend fun awaitAnchorEngine(): Synchronizer = checkNotNull(withTimeoutOrNull(ANCHOR_ENGINE_WAIT) {
        synchronizerProvider.synchronizer.flatMapLatest { engine ->
            if (engine == null) emptyFlow() else engine.status.filter { it in ANCHOR_ENGINE_STATES }.map { engine }
        }.first(synchronizerProvider::isCurrentSynchronizer)
    }) { "Waiting for the wallet connection before scheduling the migration" }

    internal fun requireRunningAnchorEngine(engine: Synchronizer) {
        requireAnchorEngine(engine)
        // Both pinned synchronizers expose their continuously updated status as a StateFlow.
        val status = (engine.status as? StateFlow<Synchronizer.Status>)?.value
        check(status in ANCHOR_ENGINE_STATES) { "Wait for the wallet connection to resume migration" }
    }

    private fun requireAnchorEngine(engine: Synchronizer) {
        check(synchronizerProvider.isCurrentSynchronizer(engine)) { "The migration wallet connection changed" }
    }

    internal suspend fun finalizeCommittedSchedule(
        sched: MigrationSchedule,
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        engine: Synchronizer,
        ownsPlan: () -> Boolean,
    ) {
        // Establish the new anchor floor before a worker starts processing the first transfer.
        check(ownsPlan()) { "The migration wallet changed" }
        requireAnchorEngine(engine)
        check(engine.restartSyncSession()) { "The migration wallet connection did not restart" }
        migrationLog("FinalizeMigrationSchedule: restarted the sync session for anchor retention.")
        val secondsPerBlock = sdk.estimatedSecondsPerBlock()
        val anchor = sched.transfers.minOfOrNull { it.anchorHeight }
            ?: (sched.preparations.minOfOrNull { it.broadcastHeight } ?: 0L)
        val rateHeight = rateReferenceHeight(sdk.estimatedChainTip(), anchor)
        val delay = delayUntilFirstStep(
            sched = sched,
            secondsPerBlock = secondsPerBlock,
            tipHeight = maxOf(anchor, rateHeight),
            nu7ActivationHeight = sdk.nu7ActivationHeight,
            rateHeight = rateHeight,
        )
        check(ownsPlan()) { "The migration wallet changed" }
        requireAnchorEngine(engine)
        migrationScheduler.scheduleAndAwait(accountKeyId, delay)
    }

    // Signing may outlast the scheduled height. Wake the worker to check readiness once due.
    // A missing or lagging tip must not add a wait for blocks already covered by the plan.
    internal fun delayUntilFirstStep(
        sched: MigrationSchedule,
        secondsPerBlock: Long,
        tipHeight: Long,
        nu7ActivationHeight: Long?,
        rateHeight: Long = tipHeight,
    ): Duration {
        val earliest =
            (
                sched.preparations.map { it.broadcastHeight } +
                    sched.transfers.map { it.nextExecutableAfterHeight }
            ).minOrNull()
                ?: return 0.seconds
        val remaining =
            estimatedSecondsBetweenHeights(tipHeight, earliest, secondsPerBlock, nu7ActivationHeight, rateHeight)
        return if (remaining <= 0) 0.seconds else remaining.seconds
    }

    companion object {
        private val ANCHOR_ENGINE_WAIT = 5.seconds
        // The SDK also reports DISCONNECTED after terminal setup failure.
        private val ANCHOR_ENGINE_STATES = setOf(Synchronizer.Status.SYNCING, Synchronizer.Status.SYNCED)
    }
}
