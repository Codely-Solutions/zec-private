package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.migration.estimatedSecondsBetweenHeights
import co.electriccoin.zcash.ui.common.model.migration.rateReferenceHeight
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Persists a signed [MigrationSchedule] and schedules the background worker for its first
 * transfer. Shared by both the hot-wallet confirm path (MigrationReviewVM, which navigates to
 * MigrationScheduledArgs itself right after calling this) and the post-Keystone-scan path
 * (MigrationScheduledVM, reached already-navigated in its own loading state) so the scheduling
 * logic isn't duplicated. Deliberately does NOT navigate — a caller reached this from within the
 * destination it would navigate to would otherwise self-navigate redundantly.
 *
 * Background delivery is scheduled unconditionally, regardless of whether the user granted the
 * Battery-optimization-exemption permission — declining it only makes background execution less
 * reliable (may be deferred by Doze), it does not disable it. Whatever the OS/system still prevents
 * is caught by [MigrationWorker][co.electriccoin.zcash.work.MigrationWorker]'s own retry-on-not-ready
 * behavior and by on-launch reconciliation
 * ([CheckMigrationRecoveryUseCase][co.electriccoin.zcash.ui.common.usecase.CheckMigrationRecoveryUseCase]),
 * not by a separate notify-only delivery mode.
 *
 * [startLiveDriverImmediately] (default `true`) lets a caller opt OUT of eagerly starting
 * [MigrationLiveDriver] here (MOB-1669, 2026-08-09): whatever prep/note-split transactions are
 * already prove-ready runs synchronously through one blocking `finalizeReadyTransfers` call inside
 * the live driver's very first loop iteration — for a large committed plan (e.g. a big Keystone
 * batch's whole note-split tree becoming prove-ready at once), up to several minutes, with no
 * progress feedback across that JNI boundary (reported: 3.5 min on Android vs instant on iOS for a
 * 3-round Keystone batch).
 *
 * iOS's equivalent commit steps — both `MigrationCommitPipeline.commitSoftware` (the hot-wallet
 * lane) and the post-Keystone-scan `storeKeystoneSignedBatch` — never eagerly start their own
 * drive loop here either: they store/sign the schedule, call a lightweight `reconcile()` (a
 * state/gate read, no proving), and return; whatever background driver iOS has picks up proving on
 * its own normal cadence. Both `MigrationScheduledVM` (post-Keystone-scan) and `MigrationReviewVM`
 * (hot-wallet confirm) pass `false` to match: the `migrationScheduler.scheduleAndAwait(...)` call above
 * already arms the WorkManager job for whenever the plan's first step is actually due, so
 * proving+broadcasting still happens — just not forced to start synchronously in the same breath
 * as the commit/ceremony finishing. The `true` default remains only for
 * [DebugStartMigrationE2EUseCase][co.electriccoin.zcash.ui.common.usecase.DebugStartMigrationE2EUseCase],
 * whose whole point is fast, immediately-observable end-to-end iteration.
 */
class FinalizeMigrationScheduleUseCase(
    private val migrationScheduler: MigrationScheduler,
    private val synchronizerProvider: SynchronizerProvider,
    private val migrationLiveDriver: MigrationLiveDriver,
) {
    suspend operator fun invoke(
        sched: MigrationSchedule,
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        startLiveDriverImmediately: Boolean = true,
    ) {
        // Protect the first proving anchor before waiting on a separate scheduler operation.
        // A failed enqueue leaves the already committed SDK plan and its sync session intact.
        val synchronizer = checkNotNull(
            synchronizerProvider.synchronizer.value?.takeIf(synchronizerProvider::isCurrentEngine)
        ) { "Migration synchronizer is unavailable" }
        check(synchronizer.restartSyncSession()) { "Migration anchor retention is unavailable" }
        check(synchronizerProvider.isCurrentEngine(synchronizer)) { "Migration synchronizer changed" }
        migrationLog("FinalizeMigrationSchedule: sync-session restart accepted for anchor retention.")
        // Measured block rate — the 75s constant grossly overestimates on the bursty testnet,
        // scheduling the first worker run far past the real due heights.
        val secondsPerBlock = sdk.estimatedSecondsPerBlock()
        migrationLog("FinalizeMigrationSchedule: scheduling ${sched.transfers.size} committed transfer(s).")
        val tipHeight =
            sched.transfers.minOfOrNull { it.anchorHeight }
                ?: (sched.preparations.minOfOrNull { it.broadcastHeight } ?: 0L)
        migrationScheduler.scheduleAndAwait(
            accountKeyId,
            delayUntilFirstStep(
                sched = sched,
                secondsPerBlock = secondsPerBlock,
                tipHeight = tipHeight,
                nu7ActivationHeight = sdk.nu7ActivationHeight,
                rateHeight = rateReferenceHeight(sdk.estimatedChainTip(), tipHeight),
            )
        )
        // Must come AFTER the sync-session restart above, never before: starting the live driver
        // first risks it entering syncRun (syncToTip) concurrently with the anchor-retention
        // restart, the exact mechanism that exists to prevent a permanent AnchorNotFound on the
        // plan's first bucket.
        if (startLiveDriverImmediately) {
            migrationLiveDriver.startIfNotRunning(accountKeyId)
        } else {
            migrationLog(
                "FinalizeMigrationSchedule: skipping eager live-driver start (MOB-1669) — " +
                    "the scheduled WorkManager job will drive this plan forward instead."
            )
        }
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
}

internal fun SynchronizerProvider.enhanceFinalizedSplit(scope: CoroutineScope, split: TransferResult.Success?) {
    if (split == null) return
    scope.launch {
        runCatching { getSynchronizerOrNull()?.enhanceTransaction(split.txId) }
            .onFailure { error ->
                if (error is CancellationException) throw error
                migrationLog("Migration activity refresh after finalization failed.")
            }
    }
}
