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
        // The measured block rate keeps the first worker near the scheduled height.
        val secondsPerBlock = sdk.estimatedSecondsPerBlock()
        val tipHeight =
            sched.transfers.minOfOrNull { it.anchorHeight }
                ?: (sched.preparations.minOfOrNull { it.broadcastHeight } ?: 0L)
        val delay = delayUntilFirstStep(
            sched = sched,
            secondsPerBlock = secondsPerBlock,
            tipHeight = tipHeight,
            nu7ActivationHeight = sdk.nu7ActivationHeight,
            rateHeight = rateReferenceHeight(sdk.estimatedChainTip(), tipHeight),
        )
        check(ownsPlan()) { "The migration wallet changed" }
        requireAnchorEngine(engine)
        migrationScheduler.scheduleAndAwait(accountKeyId, delay)
    }

    // The first step (preparation or transfer) is never "ready now" (same anchor/proposal round
    // trip as any other step, per proposeMigrationTransfers()) — the very first WorkManager job
    // must wait for it just like every job scheduled after it, not fire immediately.
    //
    // broadcastHeight/nextExecutableAfterHeight/anchorHeight/expiryHeight are block heights, not
    // timestamps — see estimatedSecondsBetweenHeights for why they must never be used directly as
    // (or against) epoch seconds (this previously made every transfer look ~56 years overdue on a
    // live device).
    //
    // [tipHeight] is the commit-tip baseline (= the min anchorHeight across transfers, which the
    // SDK always draws from the same committed chain tip). Preparations and transfers share this
    // one origin, so the delay to a preparation's broadcastHeight and the delay to a transfer's
    // nextExecutableAfterHeight are comparable block-count deltas from the same point.
    //
    // [rateHeight] is the height [secondsPerBlock] was measured at: the estimated chain tip, which is above
    // [tipHeight] (the commit anchor) by up to a bucket. See rateReferenceHeight.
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
