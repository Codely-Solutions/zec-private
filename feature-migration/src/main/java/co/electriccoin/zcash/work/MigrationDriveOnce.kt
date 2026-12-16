package co.electriccoin.zcash.work

import co.electriccoin.zcash.work.MigrationCompletionAlerts.beforeDecision as rearmBeforeDecision
import co.electriccoin.zcash.ui.common.usecase.MigrationSubmissionTransport
import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationPeek
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.migration.BuildConfig
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.recoveryIdentity
import co.electriccoin.zcash.ui.common.model.migration.estimatedSecondsBetweenHeights
import co.electriccoin.zcash.ui.common.model.migration.retryBroadcastRow
import co.electriccoin.zcash.ui.common.model.migration.toSnapshot
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.MigrationUpgradeNoticeStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What the caller should do after one [MigrationDriveOnce.run] call.
 *  - [NextWake]: the worker acknowledges its durable successor at this delay. The live driver
 *    waits before its next check and leaves the already armed WorkManager chain alone.
 *  - [LockBusy]: another caller owns the drive. The worker acknowledges a successor with the retry
 *    delay, and the live driver waits before trying again.
 *  - [Terminal]: the migration reached `Complete`, or a state that intentionally never
 *    self-schedules (`Rebuild`, `Replan`, `Expired`, `NetworkError`) — all of these need a
 *    user-driven reschedule/re-plan (or are simply done), so nothing here re-arms. Neither caller
 *    should re-arm; the live driver stops. `InvalidNote` is NOT in this list (SDK Task 9): a
 *    genuinely-unknown broadcast rejection is withheld (`Blocker::AwaitingReevaluation`) rather
 *    than terminally failed, so [handleExecuted]'s `InvalidNote` arm re-arms instead of stopping —
 *    see its doc comment.
 */
sealed class DriveOnceResult {
    data class NextWake(
        val delay: Duration,
        /** False only for already-deliberate short constants (e.g. PREP_FAST_TRACK_REARM) where
         *  the live driver's anti-spin floor would defeat their purpose. True (default) for every
         *  genuinely floorless nextWake()-derived gap. */
        val respectAntiSpinFloor: Boolean = true
    ) : DriveOnceResult()

    data class LockBusy(
        val retryDelay: Duration
    ) : DriveOnceResult()

    object RemovalManaged : DriveOnceResult()

    object Terminal : DriveOnceResult()
}

/**
 * The single "what now, do it, re-arm" function — the shared decision-and-execution logic that
 * both the WorkManager worker (survives process death) and the app-scoped live-process driver
 * (faster while the app is alive) call, so there is exactly one execution path, never two
 * divergent ones. [DRIVE_LOCK] keeps the worker and live driver from running a step at the same
 * time. The worker owns its durable successor, while the live driver uses the returned delay.
 */
class MigrationDriveOnce(
    private val applicationContext: android.content.Context,
    private val migrationNotifier: MigrationNotifier,
    private val isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val synchronizerProvider: SynchronizerProvider,
    private val lastNetworkActivity: LastNetworkActivityStorageProvider,
    private val migrationUpgradeNotice: MigrationUpgradeNoticeStorageProvider,
    private val resetProgress: ResetProgressStore,
    private val migrationTransferStateRepository: MigrationTransferStateRepository,
    private val submissionTransport: MigrationSubmissionTransport,
) {
    private val broadcastJournal = MigrationBroadcastJournal(pendingMigrationTorFailureStorageProvider)

    suspend fun awaitIdle() = DRIVE_LOCK.withLock { Unit }

    internal suspend fun <T> withIdleDrive(block: suspend () -> T): T = DRIVE_LOCK.withLock { block() }

    internal suspend fun forgetRetiredRecovery(accountKeyId: String) =
        pendingMigrationTorFailureStorageProvider.eraseAccountRecovery(accountKeyId)

    internal suspend fun readBroadcastForRetry(
        accountKeyId: String,
        recovery: MigrationBroadcastRecovery,
        stillOwns: () -> Boolean,
    ): MigrationTransferState? = withIdleDrive {
        if (!stillOwns() || !permitsForeground(accountKeyId)) return@withIdleDrive null
        if (pendingMigrationTorFailureStorageProvider.readRecovery(accountKeyId) != recovery) return@withIdleDrive null
        submissionTransport.withCurrentSdk(accountKeyId) { sdk ->
            val step = readMigrationDecision(sdk, accountKeyId, stillOwns)
                ?.step as? MigrationAdvanceStep.Broadcast ?: return@withCurrentSdk null
            sdk.getMigrationTransferStates()?.retryBroadcastRow(step.transferId)?.takeIf {
                recovery.permitsRetry(it) && stillOwns()
            }
        }
    }

    internal fun permitsForeground(accountKeyId: String): Boolean =
        !resetProgress.isPending.value && !MigrationAccountRetirement.blocks(accountKeyId)

    internal suspend fun clearRetiredPlanReminder(accountKeyId: String) {
        broadcastJournal.retire(accountKeyId, requireDurable = true)
    }

    internal suspend fun clearRetiredPlanReminder(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        canWrite: () -> Boolean,
    ) {
        if (sdk.getMigrationStateUnreconciled() !is MigrationState.InProgress && canWrite()) {
            clearRetiredPlanReminder(accountKeyId)
        }
    }

    // The SDK persists Superseded before returning Replan. A later read cannot retrieve that decision.
    internal suspend fun readMigrationDecision(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        canRead: () -> Boolean = { permitsForeground(accountKeyId) },
        onReplan: () -> Unit = {},
    ): MigrationAdvanceResult? {
        val caller = currentCoroutineContext().also { it.ensureActive() }
        return withContext(NonCancellable) {
            if (!canRead() || !permitsForeground(accountKeyId)) return@withContext null
            rearmBeforeDecision(applicationContext, sdk, accountKeyId) { caller.isActive && canRead() }
            if (!canRead() || !permitsForeground(accountKeyId)) return@withContext null
            val decision = sdk.nextStep()
            if (decision?.step == MigrationAdvanceStep.Replan) {
                onReplan()
                // The driver lock drains before account deletion or wallet reset proceeds.
                if (permitsForeground(accountKeyId)) recordRetiredPlan(accountKeyId)
                MigrationAccountRetirement.admit(accountKeyId) {
                    if (!resetProgress.isPending.value) {
                        notifyReplan(accountKeyId)
                    }
                }
            }
            decision
        }
    }

    internal suspend fun rearmCompletionIfActive(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        canRead: () -> Boolean,
    ) = MigrationCompletionAlerts.rearmIfActive(applicationContext, sdk, accountKeyId, canRead)

    suspend fun run(sdk: OrchardMigrationSdk, accountKeyId: String): DriveOnceResult {
        if (!DRIVE_LOCK.tryLock()) {
            migrationLog("MigrationDriveOnce: another drive is in progress — skipping, short retry.")
            return DriveOnceResult.LockBusy(SKIP_RETRY_DELAY)
        }
        return try {
            when {
                MigrationAccountRetirement.blocks(accountKeyId) -> DriveOnceResult.RemovalManaged
                resetProgress.isPending.value -> DriveOnceResult.Terminal
                else -> driveCurrentStep(sdk, accountKeyId)
            }
        } finally {
            DRIVE_LOCK.unlock()
        }
    }

    private suspend fun driveCurrentStep(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
    ): DriveOnceResult {
        val result = readMigrationDecision(sdk, accountKeyId)
        if (result == null) {
            migrationLog("MigrationDriveOnce: no migration in progress — nothing to do.")
            return DriveOnceResult.Terminal
        }
        val step = result.step
        migrationLog("MigrationDriveOnce: starting ${step.javaClass.simpleName}.")
        return when (step) {
            MigrationAdvanceStep.Complete -> {
                handleCompleteStep(sdk, applicationContext, accountKeyId, migrationNotifier)
            }

            is MigrationAdvanceStep.Rebuild -> {
                rebuildRun(sdk, accountKeyId)
                DriveOnceResult.Terminal
            }

            MigrationAdvanceStep.Replan -> DriveOnceResult.Terminal

            is MigrationAdvanceStep.Prove -> {
                syncRun(accountKeyId)
            }

            MigrationAdvanceStep.Reevaluate -> {
                syncRun(accountKeyId)
            }

            is MigrationAdvanceStep.Broadcast -> {
                broadcastRun(sdk, accountKeyId, step.transferId)
            }

            MigrationAdvanceStep.Waiting -> {
                waitingRun(sdk, accountKeyId, result.next)
            }

            is MigrationAdvanceStep.PausedForNetworkUpgrade -> {
                waitingRun(sdk, accountKeyId, result.next)
            }

            is MigrationAdvanceStep.InterruptedByNetworkUpgrade -> {
                interruptedRun(sdk, accountKeyId, step.activationHeight)
                DriveOnceResult.Terminal
            }
        }
    }

    /**
     * Lets a caller OTHER than the worker/live-driver pair (currently: [MigrationSendingVM]'s
     * manual-resume send) mutate the engine's send state under the same [DRIVE_LOCK] that guards
     * [run] — without going through [run]'s own Prove/Broadcast/Waiting dispatch, which
     * [MigrationSendingVM] has its own distinct retry/preflight shape for (2026-08-06 DRIVE_LOCK
     * bypass fix). Returns `null` if the lock is busy (a worker/live-driver step is actively
     * executing) instead of suspending — callers that need to wait should retry using their own
     * existing backoff, not add a second one here.
     */
    suspend fun <T> withExclusiveAccess(accountKeyId: String, block: suspend () -> T): T? =
        tryDrive { if (permitsForeground(accountKeyId)) block() else null }

    /**
     * The engine answers `nextStep` at the SCANNED tip, which can lag wall clock by hours in a
     * backgrounded wallet — nextStep is now Broadcast-authoritative (it checks
     * `next_broadcastable` at the estimated tip internally), so a due broadcast is dispatched
     * straight to [broadcastRun] by [run] and never reaches this function. `waitingRun` only
     * handles a genuine engine `Waiting`: sweep to completion, surface an unprovable blocker, or
     * re-arm.
     */
    private suspend fun waitingRun(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        peek: MigrationPeek?,
    ): DriveOnceResult {
        val states = sdk.getMigrationTransferStates()
        val allSent = states != null && states.transfers.isNotEmpty() && states.transfers.all { it.isSent }
        val hasUnprovableBlocker = states?.transfers?.any { it.blocker == MigrationBlocker.UNPROVABLE_ANCHOR } == true
        return when (waitingDisposition(allSent, hasUnprovableBlocker)) {
            WaitingDisposition.COMPLETION_SWEEP -> {
                // Everything broadcast, awaiting mining. Mining is only observed by a scan-driven
                // reconcile, so the sweep must be a REAL sync run — a passive wait would never let
                // the engine reach Complete in the background (review M2).
                migrationLog("MigrationDriveOnce: all transactions sent — completion sweep sync run.")
                syncRun(accountKeyId)
            }

            WaitingDisposition.SURFACE_UNPROVABLE -> {
                surfaceUnprovableBlocker(sdk, accountKeyId, states)
                DriveOnceResult.NextWake(lastNetworkActivity.nextWakeDelay(sdk, peek))
            }

            WaitingDisposition.RE_ARM -> {
                // Mirrors COMPLETION_SWEEP above: a passive wait can never let the scanned tip
                // catch up to a boundary the engine's peek says will become Prove-ready — only a
                // real sync can. syncRun's own else-fallback (below) safely re-arms if, after
                // syncing, there is still genuinely nothing due — no busy-loop risk. Root cause
                // and live diagnosis: 2026-08-06 overnight stall (spec in z/wt/migration/spec/).
                syncRun(accountKeyId)
            }
        }
    }

    /** Syncs and proves after the post-broadcast gap, then schedules any broadcast for a later wake. */
    private suspend fun syncRun(accountKeyId: String): DriveOnceResult =
        submissionTransport.withCurrentSdk(accountKeyId) { currentSdk ->
            syncWithCurrentTransport(currentSdk, accountKeyId)
        } ?: DriveOnceResult.NextWake(SKIP_RETRY_DELAY)

    @Suppress("ReturnCount") // Defer unavailable or retired engine work before entering proof.
    private suspend fun syncWithCurrentTransport(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
    ): DriveOnceResult {
        val synchronizer = synchronizerProvider.synchronizer.value?.takeIf(synchronizerProvider::isCurrentEngine)
            ?: return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        val stillOwnsSync = {
            synchronizerProvider.isCurrentEngine(synchronizer) && submissionTransport.permits(synchronizer) &&
                permitsForeground(accountKeyId)
        }
        if (!stillOwnsSync()) return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        val isBlocked = withTimeoutOrNull(STATUS_READ_TIMEOUT) { sdk.isSyncBlocked().firstOrNull() }
        if (isBlocked == null || !stillOwnsSync()) return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        if (isBlocked) {
            migrationLog("MigrationDriveOnce: sync run blocked by the post-broadcast privacy gate — deferring.")
            return DriveOnceResult.NextWake(maxOf(REARM_FLOOR, sdk.privacySyncBufferDuration()))
        }
        var burst: Synchronizer.SyncBurstResult? = null
        try {
            burst = synchronizer.syncToTip(timeout = SYNC_TIMEOUT)
        } finally {
            if (!burst.rejectedBeforeStart()) {
                withContext(NonCancellable) { recordNetworkActivity() }
            }
        }
        migrationLog("MigrationDriveOnce: syncToTip outcome=$burst")
        if (!stillOwnsSync() || burst.rejectedBeforeStart()) return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        val proved = sdk.finalizeReadyTransfers()
        migrationLog("MigrationDriveOnce: proved=$proved")
        if (!stillOwnsSync()) return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        // Post Pass-3-removal (2026-08-05 migration-engine-delegation work): this can now only report
        // true for a migration that was ALREADY Failed by a prior recordTransferResult tag=2/3 call —
        // there is no live foreign-spend detection path left here (advance_migration's own candidate
        // checks own that now, reached through nextStep()). Kept because "was this plan already dead"
        // is still a correct, cheap early-exit for this function.
        val invalidated = sdk.reconcileInvalidations()
        if (!stillOwnsSync()) return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        return if (invalidated) {
            // The plan is invalid (input notes spent externally) — notify and do NOT re-arm; the
            // app-open router (CheckMigrationRecoveryUseCase) takes over from here.
            migrationNotifier.notifyMigrationPlanInvalid(accountKeyId)
            MigrationScheduler(applicationContext).cancel(accountKeyId)
            migrationLog("MigrationDriveOnce: reconcile found an invalidation — stopping the work chain.")
            DriveOnceResult.Terminal
        } else {
            driveAfterSync(sdk, accountKeyId, stillOwnsSync)
        }
    }

    private suspend fun driveAfterSync(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        stillOwnsSync: () -> Boolean,
    ): DriveOnceResult {
        val decision = readMigrationDecision(sdk, accountKeyId, stillOwnsSync)
        val nextStep = decision?.step
        if (!stillOwnsSync() && nextStep != MigrationAdvanceStep.Replan) {
            return DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        }
        return when (nextStep) {
            MigrationAdvanceStep.Replan -> DriveOnceResult.Terminal

            is MigrationAdvanceStep.Broadcast -> {
                migrationLog("MigrationDriveOnce: sync done. Broadcast deferred.")
                DriveOnceResult.NextWake(sdk.privacySyncBufferDuration())
            }

            MigrationAdvanceStep.Complete -> {
                handleCompleteStep(sdk, applicationContext, accountKeyId, migrationNotifier)
            }

            is MigrationAdvanceStep.Rebuild -> {
                rebuildRun(sdk, accountKeyId)
                DriveOnceResult.Terminal
            }

            is MigrationAdvanceStep.InterruptedByNetworkUpgrade -> {
                interruptedRun(sdk, accountKeyId, nextStep.activationHeight)
                DriveOnceResult.Terminal
            }

            else -> {
                // Prove again (boundary not yet settled at the new tip) or Waiting.
                migrationLog("MigrationDriveOnce: sync done. Choosing the next wake.")
                val states = sdk.getMigrationTransferStates()
                surfaceUnprovableBlocker(sdk, accountKeyId, states, stillOwnsSync)
                val delay = if (stillOwnsSync()) {
                    lastNetworkActivity.nextWakeDelay(sdk, decision?.next)
                } else {
                    SKIP_RETRY_DELAY
                }
                DriveOnceResult.NextWake(if (stillOwnsSync()) delay else SKIP_RETRY_DELAY)
            }
        }
    }

    internal suspend fun mayBroadcastCrossing(sdk: OrchardMigrationSdk): Boolean {
        val privacyBuffer = sdk.privacySyncBufferDuration()
        val storedActivity = lastNetworkActivity.get()
        val syncing = hasUnsettledSync()
        val activity = lastNetworkActivity.latestObserved ?: storedActivity
        return decideBroadcastPreflight(
            synchronizerSyncing = syncing,
            nowEpochSeconds = nowEpochSeconds(),
            lastNetworkActivityEpochSeconds = activity?.epochSecond,
            privacyBufferSeconds = privacyBuffer.inWholeSeconds,
        ) == BroadcastPreflight.BROADCAST
    }

    internal suspend fun recordRetiredPlan(accountKeyId: String, requireDurableClear: Boolean = false) {
        retireRecoveryPlan(accountKeyId)
        broadcastJournal.retire(accountKeyId, requireDurable = requireDurableClear)
        migrationNotifier.cancelTorFailure(accountKeyId)
        migrationTransferStateRepository.clear(accountKeyId)
    }

    internal suspend fun recordCrossingOutcome(
        accountKeyId: String,
        outcome: TransferAttemptOutcome,
        recovery: MigrationBroadcastRecovery? = null,
        recoveryResolved: Boolean = false,
    ) {
        if (outcome !is TransferAttemptOutcome.Executed) return
        migrationTransferStateRepository.clear(accountKeyId)
        if (outcome.result !is TransferResult.Success) return
        if (recovery == null || recoveryResolved) {
            retireRecoveryPlan(accountKeyId)
            if (recovery != null) {
                migrationNotifier.cancelTorFailure(accountKeyId)
                clearPendingTorFailure(accountKeyId, recovery.id)
            }
        }
    }

    internal suspend fun verifyAcknowledgedBroadcast(
        sdk: OrchardMigrationSdk,
        outcome: TransferAttemptOutcome,
        recovery: MigrationBroadcastRecovery?,
    ): Boolean {
        if ((outcome as? TransferAttemptOutcome.Executed)?.result !is TransferResult.Success) return false
        // Record the acknowledged crossing before the separate SDK row read can suspend.
        withContext(NonCancellable) { recordNetworkActivity() }
        return recovery == null || withTimeoutOrNull(STATUS_READ_TIMEOUT) {
            broadcastJournal.observesSent(sdk, recovery)
        } == true
    }

    internal suspend fun armBroadcastRecovery(
        accountKeyId: String,
        row: MigrationTransferState,
        previous: MigrationBroadcastRecovery? = null,
    ): MigrationBroadcastRecovery = broadcastJournal.arm(accountKeyId, row, previous)

    internal suspend fun restoreRecoveryIfUnsubmitted(
        accountKeyId: String,
        armed: MigrationBroadcastRecovery,
        previous: MigrationBroadcastRecovery?,
    ) = broadcastJournal.restoreIfUnsubmitted(accountKeyId, armed, previous)

    internal suspend fun recordTorFailure(accountKeyId: String, recovery: MigrationBroadcastRecovery?) =
        broadcastJournal.recordTorFailure(accountKeyId, recovery)

    @Suppress("TooGenericExceptionCaught") // An acknowledged native result remains authoritative.
    private suspend fun recordNetworkActivity() {
        try {
            lastNetworkActivity.stampNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("MigrationDriveOnce: network activity persistence failed (" + e.javaClass.simpleName + ")")
        }
    }

    private suspend fun hasUnsettledSync(): Boolean {
        val synchronizer = synchronizerProvider.synchronizer.value
            ?.takeIf(synchronizerProvider::isCurrentEngine) ?: return true
        val statuses = synchronizer.status
        val current = (statuses as? StateFlow)?.value ?: withTimeoutOrNull(STATUS_READ_TIMEOUT) { statuses.first() }
        return !synchronizerProvider.isCurrentEngine(synchronizer) || when (current) {
            Synchronizer.Status.SYNCED -> !synchronizerProvider.hasRecordedSync(synchronizer)
            Synchronizer.Status.STOPPED -> false
            else -> true
        }
    }

    private suspend fun broadcastRun(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        transferId: Long,
    ): DriveOnceResult {
        val recovery = pendingMigrationTorFailureStorageProvider.readRecovery(accountKeyId)
        val states = if (recovery == null) {
            sdk.getMigrationTransferStates()
        } else {
            withTimeoutOrNull(STATUS_READ_TIMEOUT) { sdk.getMigrationTransferStates() }
        }
        if (recovery != null) {
            if (!recovery.isResolved(states)) {
                val due = states?.retryBroadcastRow(transferId)
                if (due != null && recovery.permitsRetry(due) && permitsForeground(accountKeyId)) {
                    migrationNotifier.notifyMigrationRecoveryRequired(accountKeyId)
                }
                return if (states == null) DriveOnceResult.NextWake(REARM_FLOOR) else DriveOnceResult.Terminal
            }
            migrationNotifier.cancelTorFailure(accountKeyId)
            clearPendingTorFailure(accountKeyId, recovery.id)
        }
        val candidate = states?.transfers?.firstOrNull { it.id == transferId }
        // The SDK chooses again at submission and accepts no expected transfer ID. Its candidate
        // preview can never exempt a submission from the quiet-window check.
        return if (!mayBroadcastCrossing(sdk)) {
            DriveOnceResult.NextWake(sdk.privacySyncBufferDuration())
        } else {
            withActiveBroadcast(accountKeyId) { attemptBroadcast(sdk, accountKeyId, transferId, candidate) }
        }
    }

    @Suppress("ReturnCount")
    private suspend fun attemptBroadcast(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        transferId: Long,
        nextCandidate: MigrationTransferState?,
    ): DriveOnceResult {
        val snapshotBefore = sdk.snapshot()
        val useTor = isMigrationTorEnabledStorageProvider.get(accountKeyId)
        val attempt = ScheduledBroadcast(accountKeyId, transferId, useTor)

        // Bound cancellable work. The endpoint lease remains held while an entered synchronous
        // Tor SDK call returns. After a timeout, the SDK's pending-transfer and duplicate checks
        // reconcile any server-side submission before advancing the plan.
        val outcome =
            withTimeoutOrNull(BROADCAST_ATTEMPT_TIMEOUT) {
                executeWithRetries { submitScheduledBroadcast(attempt) }
            } ?: attempt.acknowledgedSuccess
        if (attempt.replanned) return DriveOnceResult.Terminal
        val recovery = attempt.recovery
        return when (outcome) {
            null -> {
                migrationLog(
                    "MigrationDriveOnce: broadcast attempt timed out after $BROADCAST_ATTEMPT_TIMEOUT — re-arming."
                )
                scheduleNextWake(sdk, accountKeyId, floor = REARM_FLOOR)
            }

            is TransferAttemptOutcome.NothingDue -> {
                // The estimate raced ahead of the engine's own due check — re-arm normally.
                if (attempt.canClearUnsubmitted) {
                    recovery?.let { clearPendingTorFailure(accountKeyId, it.id) }
                }
                migrationLog("MigrationDriveOnce: NothingDue — waiting for the next window.")
                scheduleNextWake(sdk, accountKeyId)
            }

            is TransferAttemptOutcome.AwaitingProof -> {
                // Defensive: nextStep said Broadcast, so the engine had a proved transaction — a
                // proof can only have vanished through a concurrent reorg/rescan. Re-arm floored;
                // the next run re-asks the engine from scratch.
                if (!attempt.unresolvedSubmission) recovery?.let { clearPendingTorFailure(accountKeyId, it.id) }
                migrationLog("MigrationDriveOnce: broadcast is awaiting proof. Scheduling a wake.")
                scheduleNextWake(sdk, accountKeyId, floor = REARM_FLOOR)
            }

            is TransferAttemptOutcome.Executed -> finishScheduledBroadcast(
                sdk, attempt, outcome, snapshotBefore, sentWasPrep = nextCandidate?.isTransfer == false,
            )
        }
    }

    private suspend fun finishScheduledBroadcast(
        sdk: OrchardMigrationSdk,
        attempt: ScheduledBroadcast,
        outcome: TransferAttemptOutcome.Executed,
        snapshotBefore: LiveMigrationSnapshot?,
        sentWasPrep: Boolean,
    ): DriveOnceResult {
        val owner = attempt.owner
        val recovery = attempt.recovery
        val result = outcome.result
        withContext(NonCancellable) {
            recordCrossingOutcome(owner, outcome, recovery, attempt.recoveryResolved)
            when {
                result is TransferResult.NetworkError && result.isTorFailure -> recordTorFailure(owner, recovery)
                attempt.canClearAfter(result) -> recovery?.let { clearPendingTorFailure(owner, it.id) }
            }
        }
        return if (result is TransferResult.Success && recovery != null && !attempt.recoveryResolved) {
            DriveOnceResult.NextWake(REARM_FLOOR)
        } else {
            handleExecuted(sdk, owner, result, snapshotBefore, sentWasPrep)
        }
    }

    private suspend fun submitScheduledBroadcast(attempt: ScheduledBroadcast): TransferAttemptOutcome {
        attempt.calledNative = false
        return submissionTransport.withCurrentSdk(attempt.owner) { sdk ->
            if (!mayEnterScheduledBroadcast(attempt, sdk)) return@withCurrentSdk TransferAttemptOutcome.NothingDue
            val previous = attempt.recovery
            val row = attempt.findRowForTor(sdk)
            if (attempt.useTor && row == null) return@withCurrentSdk TransferAttemptOutcome.NothingDue
            if (!mayBroadcastAfterRetirement(attempt, sdk, row)) return@withCurrentSdk TransferAttemptOutcome.NothingDue
            try {
                currentCoroutineContext().ensureActive()
                if (row != null) {
                    // Finish recording the exact hold before dispatch cancellation can discard the write result.
                    withContext(NonCancellable) {
                        attempt.recovery = armBroadcastRecovery(attempt.owner, row, previous)
                    }
                }
                currentCoroutineContext().ensureActive()
                val quiet = mayBroadcastCrossing(sdk)
                currentCoroutineContext().ensureActive()
                if (!quiet || !permitsForeground(attempt.owner)) return@withCurrentSdk TransferAttemptOutcome.NothingDue
                attempt.calledNative = true
                sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = attempt.useTor), useEstimatedTip = true)
                    .also { outcome ->
                        attempt.observe(outcome)
                        attempt.recoveryResolved = verifyAcknowledgedBroadcast(sdk, outcome, attempt.recovery)
                    }
            } finally {
                val armed = attempt.recovery
                if (!attempt.calledNative && armed != null) {
                    restoreRecoveryIfUnsubmitted(attempt.owner, armed, previous)
                    attempt.recovery = previous
                }
            }
        } ?: TransferAttemptOutcome.NothingDue
    }

    private suspend fun mayEnterScheduledBroadcast(attempt: ScheduledBroadcast, sdk: OrchardMigrationSdk): Boolean {
        val decision = readMigrationDecision(sdk, attempt.owner, onReplan = { attempt.replanned = true })
        val step = decision?.step as? MigrationAdvanceStep.Broadcast
        return step?.transferId == attempt.transferId && permitsForeground(attempt.owner) &&
            (!attempt.useTor || mayBroadcastCrossing(sdk))
    }

    private suspend fun mayBroadcastAfterRetirement(
        attempt: ScheduledBroadcast,
        sdk: OrchardMigrationSdk,
        torRow: MigrationTransferState?,
    ): Boolean {
        val retired = pendingMigrationTorFailureStorageProvider.retiredTransfers(attempt.owner)
        if (retired.isEmpty()) return true
        val row = torRow ?: sdk.getMigrationTransferStates()?.retryBroadcastRow(attempt.transferId)
        return row != null && row.recoveryIdentity() !in retired
    }

    private suspend fun clearPendingTorFailure(accountKeyId: String, recoveryId: String) =
        broadcastJournal.clear(accountKeyId, recoveryId)

    @Suppress("ReturnCount")
    private suspend fun handleExecuted(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        result: TransferResult,
        snapshotBefore: LiveMigrationSnapshot?,
        sentWasPrep: Boolean,
    ): DriveOnceResult =
        when (result) {
            is TransferResult.Success -> {
                migrationLog("MigrationDriveOnce: sent a migration transaction.")
                // The SDK's explicit enhancement is a remote exact-ID lookup on the general wallet
                // route. Keep the crossing on its chosen route and read live migration progress locally.
                // Everything below reads the engine's post-send state live — there is no cache to
                // write through anymore (the banner reads the same live states).
                val snapshot = sdk.snapshot()
                if (sentWasPrep) {
                    // "Transfer 0 of 11 complete" after a note split confused users (the crossing
                    // count ignores splits) — splits announce their own progress.
                    migrationNotifier.notifyNoteSplitProgress(
                        accountKeyId,
                        completedSplits = snapshot?.preparations?.count { it.isSent } ?: 0,
                        totalSplits = snapshot?.preparations?.size ?: 0,
                    )
                }
                // Single post-send engine read for every decision below (review L5).
                val postStates = sdk.getMigrationTransferStates()
                val anyUnsent = postStates?.transfers?.any { !it.isSent } == true
                if (anyUnsent) {
                    // A due preparation can wake at the earliest permitted time. The next generic
                    // submission will still recheck quiet because the SDK can select a crossing.
                    if (nextDueUnsentIsPreparation(postStates, sdk.estimatedChainTip())) {
                        val delay = maxOf(PREP_FAST_TRACK_REARM, sdk.privacySyncBufferDuration())
                        migrationLog("MigrationDriveOnce: ready preparation next — waking after $delay")
                        if (!sentWasPrep && snapshot != null) {
                            migrationNotifier.notifyTransferComplete(
                                accountKeyId,
                                snapshot.completedCount,
                                snapshot.totalCount,
                            )
                        }
                        DriveOnceResult.NextWake(delay, respectAntiSpinFloor = false)
                    } else {
                        if (!sentWasPrep && snapshot != null) {
                            migrationNotifier.notifyTransferComplete(
                                accountKeyId,
                                snapshot.completedCount,
                                snapshot.totalCount,
                            )
                        }
                        scheduleNextWake(sdk, accountKeyId, floor = sdk.privacySyncBufferDuration())
                    }
                } else {
                    // Everything sent — keep observing until the engine reports Complete (the
                    // completeRun stop). The next wake lands in waitingRun's completion-sweep
                    // branch, which runs a REAL sync so mining is actually observed (review M2).
                    migrationLog("MigrationDriveOnce: all transfers sent — completion check due next.")
                    scheduleNextWake(sdk, accountKeyId, floor = sdk.privacySyncBufferDuration())
                }
            }

            is TransferResult.NetworkError -> {
                // Retries already exhausted (or the failure was non-retryable) inside
                // executeWithRetries — settle into an error state now rather than asking
                // WorkManager for yet another attempt.
                migrationLog("MigrationDriveOnce: network error after retries, isTorFailure=${result.isTorFailure}")
                if (result.isTorFailure) {
                    migrationNotifier.notifyMigrationTorFailure(accountKeyId)
                } else if (snapshotBefore?.nextPending != null) {
                    // Nothing else re-arms a future attempt for a non-retryable failure — the
                    // user must open the app and act, same as a missed/stalled window.
                    migrationNotifier.notifyManualConfirmationRequired(
                        accountKeyId,
                        snapshotBefore.nextPending!!.index + 1,
                        snapshotBefore.totalCount,
                    )
                }
                DriveOnceResult.Terminal
            }

            TransferResult.InvalidNote -> {
                // SDK Task 9 behavior change (spec 2026-08-05-migration-engine-full-delegation-design.md
                // §5): a genuinely-unknown broadcast rejection is now reported to the engine via
                // report_broadcast_failure (recordTransferResult tag=4) instead of being terminally
                // failed (tag=2's old behavior for this exact case). mapSubmitResult's non-gRPC-Failure
                // `else` branch — the ONLY producer of TransferResult.InvalidNote in the SDK — is what
                // reaches here (via executeNextPendingTransfer, this driver's only path into
                // handleExecuted), and that call site always applies the tag=2 -> tag=4 override. So the
                // persisted migration state after this outcome is InProgress, with the transaction
                // withheld under Blocker::AwaitingReevaluation — NOT RequiresAttention(InvalidTransfer)
                // as the old comment here claimed. No user action is required: the transaction is
                // offered again once the wallet's scan reaches the rejecting node's observed tip and
                // advance_migration adjudicates it — surfaced on a later nextStep() call as
                // MigrationAdvanceStep.Reevaluate, which run()'s Reevaluate branch drives via a real
                // syncRun. So: withhold + re-arm, NOT terminal-fail + notify — notifying "plan invalid"
                // here would be a false alarm for what is very often a transient rejection. (If the
                // transfer genuinely cannot mine, advance_migration's own foreign-spend detection
                // eventually routes it to Replan -> replanRun, which DOES notify the user.)
                migrationLog(
                    "MigrationDriveOnce: broadcast rejected for an unknown reason — withheld pending " +
                        "reevaluation, re-arming."
                )
                scheduleNextWake(sdk, accountKeyId)
            }

            TransferResult.Expired -> {
                // State is now RequiresAttention(TransferExpired) — the anchor expired before the
                // broadcast could happen. Distinct copy from InvalidNote, same terminal handling.
                migrationLog("MigrationDriveOnce: transfer expired — user action required on next open.")
                migrationNotifier.notifyTransferExpired(accountKeyId)
                DriveOnceResult.Terminal
            }
        }

    /**
     * The engine wants a transfer rebuilt (expired today; unprovable-anchor too once the engine
     * change request ships). A rebuild needs a fresh signature, so it is user-driven: surface the
     * attention notification and stop re-arming — the home banner and the app-open router route
     * the user into the invalid/reschedule screen, and recovery re-arms the chain afterwards.
     */
    private suspend fun rebuildRun(sdk: OrchardMigrationSdk, accountKeyId: String) {
        val snapshot = sdk.snapshot()
        migrationLog("MigrationDriveOnce: engine requests a rebuild. The user must reschedule.")
        migrationNotifier.notifyRescheduleRequired(
            accountKeyId,
            (snapshot?.nextPending?.index?.plus(1)) ?: 1,
            snapshot?.totalCount ?: 0,
        )
    }

    /**
     * The engine says the WHOLE plan is dead (past the committed replan threshold — see
     * [MigrationAdvanceStep.Replan]'s doc), not just one transfer. Unlike [rebuildRun] there is no
     * single transfer to point at. The entire plan
     * needs a user-driven re-plan/reschedule. Same terminal handling as a rebuild: surface the
     * attention notification and stop re-arming — the home banner and the app-open router take it
     * from here.
     */
    private fun notifyReplan(accountKeyId: String) {
        migrationLog(
            "MigrationDriveOnce: engine requests Replan — the whole plan is dead, user-driven reschedule required."
        )
        migrationNotifier.notifyRetiredPlan(accountKeyId)
    }

    /**
     * A network upgrade left the run with a transaction built for the old consensus branch, which
     * no block accepts. Cancelling ends the run and releases its unsent notes (transfers already
     * confirmed stay migrated; funds in sent but unconfirmed ones can stay reserved until they expire
     * and the wallet syncs), then the one-time Home notice offers a new migration of what is
     * left. The notice is raised only after the cancel succeeded: a failed cancel throws, so the
     * next drive sees the same interrupted answer and tries again.
     */
    private suspend fun interruptedRun(sdk: OrchardMigrationSdk, accountKeyId: String, activationHeight: Long) {
        migrationLog(
            "MigrationDriveOnce: the network upgrade at height $activationHeight interrupted the run. " +
                "Cancelling it and offering a new migration."
        )
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            if (permitsForeground(accountKeyId)) {
                sdk.cancelMigrationRun()
                recordRetiredPlan(accountKeyId)
                migrationUpgradeNotice.markPending(accountKeyId)
            }
        }
    }

    /**
     * The late-dependency guard veto that used to synthesize [MigrationBlocker.UNPROVABLE_ANCHOR]
     * shipped its fix upstream (rc.6: `engine::prove_transfer` re-draws the boundary at prove time
     * instead) — the backend no longer emits blocker code 6 (see `migration.rs`'s
     * `BLOCKER_UNPROVABLE_ANCHOR` comment, RESERVED not reused). This is now effectively dead —
     * kept only for wire compatibility with the same reserved code, mirroring the SDK's own
     * `6 -> MigrationBlocker.UNPROVABLE_ANCHOR` mapping — not removed outright given how widely
     * [MigrationBlocker.UNPROVABLE_ANCHOR] is still threaded through the UI layer
     * (`MigrationProgressVM`, `MigrationHomeMessageSourceImpl`, `MigrationTransferStatus`).
     */
    private suspend fun surfaceUnprovableBlocker(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        states: MigrationTransferStates?,
        isStillAllowed: () -> Boolean = { true },
    ) {
        val blocked = states?.transfers?.any { it.blocker == MigrationBlocker.UNPROVABLE_ANCHOR } ?: false
        if (!blocked || !isStillAllowed()) return
        val snapshot = sdk.snapshot()
        if (!isStillAllowed()) return
        migrationLog("MigrationDriveOnce: an unprovable anchor requires the user to reschedule.")
        migrationNotifier.notifyRescheduleRequired(
            accountKeyId,
            (snapshot?.nextPending?.index?.plus(1)) ?: 1,
            snapshot?.totalCount ?: 0,
        )
    }

    private suspend fun scheduleNextWake(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        floor: Duration = Duration.ZERO,
    ): DriveOnceResult {
        val decision = readMigrationDecision(sdk, accountKeyId)
        return if (decision?.step == MigrationAdvanceStep.Replan) {
            DriveOnceResult.Terminal
        } else if (!permitsForeground(accountKeyId)) {
            DriveOnceResult.NextWake(SKIP_RETRY_DELAY)
        } else {
            DriveOnceResult.NextWake(lastNetworkActivity.nextWakeDelay(sdk, decision?.next, floor))
        }
    }

    companion object {
        /** Process-wide: worker and live driver share this one instance. */
        private val DRIVE_LOCK = Mutex()
        private val activeBroadcast = MutableStateFlow<String?>(null)
        internal val activeBroadcastOwner: StateFlow<String?> = activeBroadcast

        /** Call only while owning the drive lock. A running submission is not a recovery action. */
        internal suspend fun <T> withActiveBroadcast(accountKeyId: String, block: suspend () -> T): T {
            activeBroadcast.value = accountKeyId
            return try {
                block()
            } finally {
                activeBroadcast.value = null
            }
        }

        private val recoveryPlans = java.util.concurrent.ConcurrentHashMap<String, Any>()

        internal fun captureRecoveryPlan(accountKeyId: String): () -> Boolean {
            val original = recoveryPlans[accountKeyId]
            return { recoveryPlans[accountKeyId] === original }
        }

        internal fun retireRecoveryPlan(accountKeyId: String) {
            recoveryPlans[accountKeyId] = Any()
        }

        internal suspend fun <T> tryDrive(block: suspend () -> T): T? {
            if (!DRIVE_LOCK.tryLock()) return null
            try {
                return block()
            } finally {
                DRIVE_LOCK.unlock()
            }
        }

        /**
         * How long a caller that lost the lock race waits before trying again. Deliberately
         * larger than a normal step's duration to avoid repeatedly replacing wakes while a native
         * synchronization or network attempt still owns the drive.
         */
        private val SKIP_RETRY_DELAY = 30.seconds
    }
}

/** Combines an already read SDK projection with the wallet's privacy quiet gap. */
private suspend fun LastNetworkActivityStorageProvider.nextWakeDelay(
    sdk: OrchardMigrationSdk,
    peek: MigrationPeek?,
    floor: Duration = Duration.ZERO,
): Duration {
    val states = sdk.getMigrationTransferStates()
    val est = sdk.estimatedChainTip()
    val activity = latestObserved ?: get()
    val delay =
        nextWake(
            states,
            est,
            sdk.estimatedSecondsPerBlock(),
            lastActivityEpochSeconds = activity?.epochSecond,
            privacyBufferSeconds = sdk.privacySyncBufferDuration().inWholeSeconds,
            nowEpochSeconds = nowEpochSeconds(),
            peek = peek,
            nu7ActivationHeight = sdk.nu7ActivationHeight,
        )
    migrationLog("MigrationDriveOnce: selected the next wake (cadenceFallback=${delay == null}).")
    return maxOf(delay ?: migrationCadence(), floor)
}


private class ScheduledBroadcast(val owner: String, val transferId: Long, val useTor: Boolean) {
    var replanned = false
    var recovery: MigrationBroadcastRecovery? = null
    var calledNative = false
    var recoveryResolved = false
    var unresolvedSubmission = false
        private set
    var acknowledgedSuccess: TransferAttemptOutcome.Executed? = null
        private set

    val canClearUnsubmitted get() = calledNative && !unresolvedSubmission

    fun canClearAfter(result: TransferResult): Boolean = result !is TransferResult.Success && !unresolvedSubmission

    suspend fun findRowForTor(sdk: OrchardMigrationSdk): MigrationTransferState? {
        if (!useTor) return null
        return sdk.getMigrationTransferStates()
            ?.retryBroadcastRow(transferId)
            ?.takeUnless { recovery?.permitsRetry(it) == false }
    }

    fun observe(outcome: TransferAttemptOutcome) {
        if (outcome is TransferAttemptOutcome.Executed) {
            when (outcome.result) {
                is TransferResult.NetworkError -> unresolvedSubmission = true
                is TransferResult.Success -> acknowledgedSuccess = outcome
                else -> Unit
            }
        }
    }
}

private fun Synchronizer.SyncBurstResult?.rejectedBeforeStart() =
    this == Synchronizer.SyncBurstResult.PRIVACY_BLOCKED || this == Synchronizer.SyncBurstResult.UNAVAILABLE

/** Live snapshot of this SDK's engine states — the worker's plan view (never cached). */
private suspend fun OrchardMigrationSdk.snapshot(): LiveMigrationSnapshot? =
    getMigrationTransferStates()?.let {
        val est = estimatedChainTip()
        it.toSnapshot(
            estimatedTip = if (est >= 0) est else it.tipHeight,
            secondsPerBlock = estimatedSecondsPerBlock(),
            nowEpochSeconds = nowEpochSeconds(),
            nu7ActivationHeight = nu7ActivationHeight,
        )
    }

private val STATUS_READ_TIMEOUT = 2.seconds
internal val SYNC_TIMEOUT = 3.minutes
internal val REARM_FLOOR = 60.seconds
private val BROADCAST_ATTEMPT_TIMEOUT = 3.minutes

/**
 * Re-arm delay for the preparation fast-track: back-to-back scheduling for ready prep batches
 * (WorkManager dispatch latency is the only real gap).
 */
internal val PREP_FAST_TRACK_REARM = 1.seconds

internal const val MIN_REARM_SECONDS = 60L

/** Returns the current wall-clock time as epoch seconds. Extracted for testability. */
internal fun nowEpochSeconds(): Long = Clock.System.now().epochSeconds

/**
 * Fallback-only cadence: 5 min on testnet, 60 min on mainnet. Used ONLY when neither the engine's
 * wake-up schedule nor live transfer states (or the tip estimate) are available — every regular
 * wake is computed from the engine's own schedule instead (see [nextWake]).
 *
 * Uses [BuildConfig.FLAVOR] because the SDK's network id is not cheaply reachable from a static
 * context without a full OrchardMigrationSdk instance.
 */
internal fun migrationCadence(): Duration =
    if (BuildConfig.FLAVOR.contains("testnet", ignoreCase = true)) 5.minutes else 60.minutes

// Same attempt count (3) as MigrationSendingVM.sendOnce()'s foreground retry loop — but not the
// same retry trigger: sendOnce() retries while polling for readiness (result == null) and stops
// on any non-null result; this retries only on a retryable NetworkError and stops on null. Each
// loop is correct for its own context (foreground polls for the transfer becoming ready;
// background rides out a flaky network) — they just happen to share the same attempt budget.
private const val MAX_BROADCAST_ATTEMPTS = 3
private const val BROADCAST_RETRY_DELAY_MS = 1500L

/**
 * Calls [attempt] up to [maxAttempts] times, retrying only while the result is an
 * [TransferAttemptOutcome.Executed] wrapping a retryable [TransferResult.NetworkError] — anything
 * else (NothingDue, AwaitingProof, a non-retryable error, success) short-circuits immediately.
 * Returns null only when [attempt] itself returns null (should not happen with the current SDK
 * contract, but guards against future changes). Top-level and `internal` (rather than a private
 * method on [MigrationDriveOnce]) specifically so it's unit-testable without Koin or WorkManager,
 * neither of which this codebase has test infrastructure for today.
 */
internal suspend fun executeWithRetries(
    maxAttempts: Int = MAX_BROADCAST_ATTEMPTS,
    retryDelayMs: Long = BROADCAST_RETRY_DELAY_MS,
    attempt: suspend () -> TransferAttemptOutcome,
): TransferAttemptOutcome? {
    var result: TransferAttemptOutcome? = null
    for (i in 0 until maxAttempts) {
        if (i > 0) delay(retryDelayMs)
        result = attempt()
        val current = result
        val shouldRetry =
            current is TransferAttemptOutcome.Executed &&
                current.result is TransferResult.NetworkError &&
                (current.result as TransferResult.NetworkError).retryable
        if (!shouldRetry) break
    }
    return result
}

/**
 * What a broadcast run should do before calling the SDK's executeNextPendingTransfer.
 *
 * - [BroadcastPreflight.DEFER] — the foreground synchronizer is actively syncing, OR the privacy
 *   quiet gap since the last network activity has not yet elapsed. Engine untouched.
 * - [BroadcastPreflight.BROADCAST] — all sources are quiet and the gap has elapsed.
 */
internal enum class BroadcastPreflight { BROADCAST, DEFER }

/**
 * Pure preflight decision for a broadcast run — takes pre-computed scalars so it is unit-testable
 * without Koin, WorkManager or a real SDK.
 *
 * [lastNetworkActivityEpochSeconds] is null when no activity has ever been stamped (first run);
 * in that case the gap check is skipped and BROADCAST is returned.
 */
internal fun decideBroadcastPreflight(
    synchronizerSyncing: Boolean,
    nowEpochSeconds: Long,
    lastNetworkActivityEpochSeconds: Long?,
    privacyBufferSeconds: Long,
): BroadcastPreflight = when {
    synchronizerSyncing -> BroadcastPreflight.DEFER
    lastNetworkActivityEpochSeconds != null &&
        nowEpochSeconds - lastNetworkActivityEpochSeconds < privacyBufferSeconds -> BroadcastPreflight.DEFER
    else -> BroadcastPreflight.BROADCAST
}

/**
 * The earliest unsent transaction in schedule order (id as tiebreak) — the "what comes next"
 * display/pacing candidate when nothing is broadcastable yet.
 */
internal fun earliestUnsent(states: MigrationTransferStates?): MigrationTransferState? =
    states
        ?.transfers
        ?.filter { !it.isSent }
        ?.sortedWith(compareBy({ it.scheduledHeight }, { it.id }))
        ?.firstOrNull()

/**
 * True when the earliest unsent transaction is a PREPARATION that is already proved and due by
 * the estimated tip. The result selects the next wake after a prep broadcast
 * (no send spacing: the prep tree is one
 * logical unit; within a layer there is no one-at-a-time requirement).
 */
internal fun nextDueUnsentIsPreparation(states: MigrationTransferStates?, estimatedTip: Long): Boolean {
    val next = earliestUnsent(states) ?: return false
    return !next.isTransfer && next.isProved && next.scheduledHeight <= estimatedTip
}

/**
 * Estimated-tip broadcast acceleration predicate: a proved, unsent, non-stuck transaction whose
 * scheduled height the estimated tip has already crossed. The engine's own `nextStep` cannot see
 * past the scanned tip; this is the app-side bridge that keeps a backgrounded wallet broadcasting
 * on time (the actual send still re-verifies through the engine).
 */
internal fun broadcastDueByEstimate(states: MigrationTransferStates, estimatedTip: Long): Boolean {
    if (estimatedTip < 0L) return false
    return states.transfers.any {
        !it.isSent &&
            it.isProved &&
            it.blocker != MigrationBlocker.UNPROVABLE_ANCHOR &&
            it.scheduledHeight <= estimatedTip
    }
}

/**
 * What a genuine engine `Waiting` verdict resolves to (nextStep is Broadcast-authoritative, so a
 * due broadcast never reaches this decision — see [MigrationDriveOnce] `waitingRun`).
 */
internal enum class WaitingDisposition { COMPLETION_SWEEP, SURFACE_UNPROVABLE, RE_ARM }

/**
 * `nextStep()`'s `STEP_COMPLETE` is ambiguous on its own: the engine's `next_step` reports
 * `Complete` the instant a migration is TERMINAL (state.rs's `is_terminal()` short-circuit, checked
 * before anything else) — which is true not only for a genuinely finished migration but also for
 * one this same driver just marked `Superseded` (Task 7's `markMigrationSuperseded`, fired from
 * `OrchardMigrationSdkImpl.nextStep()`'s `STEP_REPLAN` branch) or `Failed`. A Superseded migration
 * was already handled at the moment it superseded — `replanRun`'s `notifyRescheduleRequired` — so a
 * LATER call landing here must not re-surface it as done. [sdk]'s `getMigrationState()` resolves
 * the ambiguity: it reads the persisted status directly (Superseded maps to `ReadyToPropose`, not
 * `Complete` — see `derive_migration_state` in `migration.rs`).
 * The fallback is cleared only for a genuinely complete migration.
 * Top-level
 * (rather than a method on [MigrationDriveOnce]) so adding this disambiguation does not itself push
 * the class over its function-count budget.
 */
private suspend fun handleCompleteStep(
    sdk: OrchardMigrationSdk,
    context: android.content.Context,
    accountKeyId: String,
    migrationNotifier: MigrationNotifier,
): DriveOnceResult {
    // The caller holds the drive lock, so a new plan cannot replace this completion.
    if (isMigrationActuallyComplete(sdk.getMigrationState())) {
        withContext(Dispatchers.IO) {
            MigrationScheduler.withdrawCompletedFallback(context, accountKeyId) { firstCompletion ->
                migrationNotifier.cancelStepDue(accountKeyId)
                if (firstCompletion) MigrationCompletionAlerts.post(context, accountKeyId, migrationNotifier)
            }
        }
        migrationLog("MigrationDriveOnce: migration complete. Stopping the work chain.")
    } else {
        migrationLog("MigrationDriveOnce: the engine reported a terminal step with no completed migration.")
    }
    return DriveOnceResult.Terminal
}

/**
 * The Superseded-vs-Complete disambiguation predicate — see [handleCompleteStep]'s doc for why
 * the step alone is ambiguous. Only a genuine [MigrationState.Complete] counts — every other case
 * (notably [MigrationState.ReadyToPropose], what a Superseded migration maps to) means
 * the finished-migration log applies only to a genuine completion.
 */
internal fun isMigrationActuallyComplete(migrationState: MigrationState): Boolean =
    migrationState is MigrationState.Complete

internal fun waitingDisposition(allSent: Boolean, hasUnprovableBlocker: Boolean): WaitingDisposition =
    when {
        allSent -> WaitingDisposition.COMPLETION_SWEEP
        hasUnprovableBlocker -> WaitingDisposition.SURFACE_UNPROVABLE
        else -> WaitingDisposition.RE_ARM
    }

/**
 * The engine-side "when?" projection (core sync call 2026-08-05 §1/§2.4's end-state): the
 * engine's own peek-ahead at the next execution point ([MigrationPeek], from
 * [OrchardMigrationSdk.nextStep]'s [MigrationAdvanceResult.next]), converted to a wall-clock
 * delay at the measured block rate, floored at [MIN_REARM_SECONDS] (WorkManager slack / hot-loop
 * guard). Returns `null` (cadence fallback) when the tip estimate or the peek is unavailable.
 *
 * This is now the SOLE source of the engine-side wake height — no home-grown merge of
 * [OrchardMigrationSdk.syncWakeupSchedule] and a due-height scan over
 * [OrchardMigrationSdk.getMigrationTransferStates]. The peek needs no unprovable-anchor
 * exclusion the way that scan used to: it is re-verified against the store's satisfiability
 * oracle on every call (see [MigrationPeek]'s "holds only as of the call that returned it" doc)
 * rather than accumulating stale entries the way the app's own wake-up bookkeeping could.
 *
 * Engine-only — does not know about the app's privacy quiet gap; see [nextWake], which folds this
 * in with the gap term and is what callers should use.
 */
internal fun computeEngineWakeDelay(
    est: Long,
    secondsPerBlock: Long,
    peek: MigrationPeek?,
    nu7ActivationHeight: Long?,
): Duration? {
    if (est < 0L || peek == null) return null
    return estimatedSecondsBetweenHeights(est, maxOf(peek.height, est), secondsPerBlock, nu7ActivationHeight)
        .coerceAtLeast(MIN_REARM_SECONDS)
        .seconds
}

/**
 * The single re-arm source of truth (spec §5): `min(engine peek, app privacy-gap expiry)`.
 * The gap is an app concept the clock-free engine cannot express — a proved, unsent transaction
 * that is already due by estimate is broadcast-ready, but if we are inside the post-sync/
 * post-broadcast quiet window, the earliest it can actually go out is `quietUntil`. Re-arming to
 * the engine peek alone would ignore that wait; re-arming to the gap alone would ignore a nearer
 * engine wake (e.g. a cheaper prove). Do NOT sync while only the gap is pending — that would
 * reset it and starve the due broadcast (spec §4).
 *
 * The gap term ([states]/[broadcastDueByEstimate]) is deliberately untouched by the peek-ahead
 * adoption — core sync call §3 rules privacy-timing/quiet-gap heuristics a SEPARATE, not-yet-
 * scoped follow-up, not something the engine's execution-point peek is meant to replace.
 */
internal fun nextWake(
    states: MigrationTransferStates?,
    est: Long,
    secondsPerBlock: Long,
    lastActivityEpochSeconds: Long?,
    privacyBufferSeconds: Long,
    nowEpochSeconds: Long,
    peek: MigrationPeek?,
    nu7ActivationHeight: Long?,
): Duration? {
    val broadcastReadyGapped = states != null && broadcastDueByEstimate(states, est)
    val gapDelay =
        if (broadcastReadyGapped && lastActivityEpochSeconds != null) {
            val quietUntil = lastActivityEpochSeconds + privacyBufferSeconds
            (quietUntil - nowEpochSeconds).coerceAtLeast(0L).seconds
        } else {
            null
        }
    val engineDelay = computeEngineWakeDelay(est, secondsPerBlock, peek, nu7ActivationHeight)
    return listOfNotNull(engineDelay, gapDelay).minOrNull()
}
