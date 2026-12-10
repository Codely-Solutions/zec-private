package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.estimatedSecondsBetweenHeights
import co.electriccoin.zcash.ui.common.model.migration.rateReferenceHeight
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.work.MigrationLiveDriver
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
 * (hot-wallet confirm) pass `false` to match: the `migrationScheduler.schedule(...)` call above
 * already arms the WorkManager job for whenever the plan's first step is actually due, so
 * proving+broadcasting still happens — just not forced to start synchronously in the same breath
 * as the commit/ceremony finishing. The `true` default remains only for
 * [DebugStartMigrationE2EUseCase][co.electriccoin.zcash.ui.common.usecase.DebugStartMigrationE2EUseCase],
 * whose whole point is fast, immediately-observable end-to-end iteration.
 */
class FinalizeMigrationScheduleUseCase(
    private val migrationScheduler: MigrationScheduler,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val synchronizerProvider: SynchronizerProvider,
    private val migrationLiveDriver: MigrationLiveDriver,
) {
    suspend operator fun invoke(
        sched: MigrationSchedule,
        mode: MigrationMode,
        startLiveDriverImmediately: Boolean = true,
    ) {
        val sdk = getOrchardMigrationSdk()
        val accountKeyId = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        finalizeCommittedSchedule(sched, sdk, accountKeyId, awaitAnchorEngine(), startLiveDriverImmediately) { true }
    }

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
        startLiveDriverImmediately: Boolean,
        ownsPlan: () -> Boolean,
    ) {
        // Establish the new anchor floor before a worker starts processing the first transfer.
        check(ownsPlan()) { "The migration wallet changed" }
        requireAnchorEngine(engine)
        check(engine.restartSyncSession()) { "The migration wallet connection did not restart" }
        migrationLog("FinalizeMigrationSchedule: restarted the sync session for anchor retention.")
        // The measured block rate keeps the first worker near the scheduled height.
        val secondsPerBlock = sdk.estimatedSecondsPerBlock()
        logCommittedBoundaries(sdk)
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
        // Must come AFTER the sync-session restart above, never before: starting the live driver
        // first risks it entering syncRun (syncToTip) concurrently with the anchor-retention
        // restart, the exact mechanism that exists to prevent a permanent AnchorNotFound on the
        // plan's first bucket.
        if (startLiveDriverImmediately && ownsPlan() && synchronizerProvider.isCurrentSynchronizer(engine)) {
            migrationLiveDriver.startIfNotRunning(accountKeyId)
        } else {
            migrationLog(
                "FinalizeMigrationSchedule: skipping eager live-driver start (MOB-1669) — " +
                    "the scheduled WorkManager job will drive this plan forward instead."
            )
        }
    }

    /**
     * Post-commit discoverability log (Issue 1): re-surface the engine's REAL per-transfer anchor
     * boundaries from the Kotlin side, right after the commit, so `grep MIGRATION_DIAG` shows the
     * true committed anchors without having to read the Rust `committedPlan:` dump.
     *
     * The propose-time app log (MigrationReviewVM.logProposedPlan) deliberately carries no
     * `boundary=` — anchor boundaries are drawn only at COMMIT (commit_preparation), so a proposal
     * has none. This reads them back from [OrchardMigrationSdk.getMigrationTransferStates], which
     * surfaces `anchorBoundaryHeight` per transfer (null for preparations — they anchor to the
     * natural tip, not a drawn grid boundary). Correlates by the stable transfer id (never array
     * index — ZIP 318 shuffles the two orderings apart). Best-effort: a failed/absent read logs a
     * single warning and is otherwise silent, never blocking the commit's scheduling/navigation.
     */
    private suspend fun logCommittedBoundaries(sdk: OrchardMigrationSdk) {
        val states = runCatching { sdk.getMigrationTransferStates() }.getOrNull()
        if (states == null) {
            migrationLog("committedPlan(app): no live transfer states available post-commit")
            return
        }
        migrationLog(
            buildString {
                appendLine(
                    "committedPlan(app): ${states.transfers.size} transaction(s), scannedTip=${states.tipHeight}"
                )
                states.transfers
                    .sortedBy { it.scheduledHeight }
                    .forEach { t ->
                        appendLine(
                            "MIGRATION_DIAG committedPlan(app): id=${t.id} " +
                                "kind=${if (t.isTransfer) "Transfer" else "Preparation"} " +
                                "scheduled=${t.scheduledHeight} " +
                                "boundary=${t.anchorBoundaryHeight ?: "natural"} " +
                                "proved=${t.isProved} sent=${t.isSent}"
                        )
                    }
            }.trimEnd()
        )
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
