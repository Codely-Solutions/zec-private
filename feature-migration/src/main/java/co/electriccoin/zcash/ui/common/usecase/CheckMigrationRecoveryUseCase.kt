package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.mayOfferBroadcastRetry
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.work.MigrationAccountRetirement
import co.electriccoin.zcash.work.MigrationCompletionAlerts
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import co.electriccoin.zcash.work.MigrationWorkerHeartbeat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Single source of truth for migration re-entry routing AND for starting/reviving migration
 * execution on app-lifecycle events — MainActivity's onResume() and RootNavGraph's
 * secretState-driven redirect both delegate here instead of calling the SDK checks directly, so
 * the two never drift out of sync with each other or with this ordering. Cheap and idempotent
 * (NavigationRouter dedupes identical commands; the driver-start/worker-revival block below is
 * per-account idempotent too).
 *
 * After Task 6 (remove app-open auto-navigation), the ONLY auto-navigation that fires here is the
 * Tor-failure branch: a pending background Tor failure offers Progress for an explicit retry.
 * That branch stays scoped to the currently SELECTED account —
 * it's about what to show the user right now, unlike the driver-start/worker-revival block below.
 *
 * All other migration states (RequiresAttention, ReadyToSend, Overdue, Complete, the
 * unprovable-anchor attention state) are reachable exclusively via the home banner + button
 * (HomeVM.onMigrationMessageClick), preventing repeated screen hijacking on every launch during a
 * healthy migration.
 *
 * The driver-start/worker-revival block enumerates EVERY account (2026-08-0X), not just the
 * selected one: `MigrationLiveDriver`/`MigrationDriveOnce.DRIVE_LOCK` are per-account already, and
 * a migration committed for a Keystone account keeps running whether or not that account is
 * currently selected in the UI — this is the sole place migration execution gets triggered from
 * (besides `FinalizeMigrationScheduleUseCase`'s own post-commit start for the account that was
 * just committed), so it must not silently skip a non-selected account. It and the
 * stale-write-ahead-plan clear are NOT navigation — they are retained unchanged in spirit, just
 * widened from one account to all of them.
 */
class CheckMigrationRecoveryUseCase(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val navigationRouter: NavigationRouter,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val accountDataSource: AccountDataSource,
    private val context: Context,
    private val migrationLiveDriver: MigrationLiveDriver,
    private val migrationNotifier: MigrationNotifier,
    private val synchronizerProvider: SynchronizerProvider,
    private val walletTransport: WalletTransportAccess = WalletTransportAccess(),
    /** Extracted for testability — production default checks WorkManager. */
    private val getWorkerRunState: suspend (String) -> MigrationWorkerRunState = {
        migrationWorkerRunState(context, it)
    },
    /**
     * Extracted for testability. Production confirms the new wake and preserves work already scheduled for this owner.
     */
    private val scheduleNow: suspend (String, Long) -> Unit = { owner, version ->
        MigrationScheduler(context).scheduleIfMissing(owner, expectedVersion = version)
    },
    private val resetPending: StateFlow<Boolean> = MutableStateFlow(false),
    private val cancelRemovedWake: suspend (String) -> Unit = { MigrationScheduler(context).cancelAndWait(it) },
    private val reconcileScheduledWake: suspend (String, Long) -> Unit = { owner, version ->
        MigrationScheduler(context).reconcileScheduledWake(owner, version)
    },
) {
    @Suppress("TooGenericExceptionCaught") // Foreground recovery handles native SDK and storage failures together.
    suspend operator fun invoke(
        requestProgress: (String, () -> Boolean) -> Unit = { owner, permits ->
            if (permits()) navigationRouter.replaceAll(MigrationProgressArgs(owner))
        },
    ) {
        if (!recoveryMutex.tryLock()) return
        try {
            val generation = MigrationScheduler.walletWakeVersion()
            val elapsed = lastRun?.takeIf { it.first == generation }?.second?.elapsedNow()
            if (!resetPending.value && (elapsed == null || elapsed >= RUN_THROTTLE)) {
                recoverPersistedWallet(generation, requestProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("MigrationRecovery: unavailable (${e.javaClass.simpleName}). Retry on next trigger.")
        } finally {
            recoveryMutex.unlock()
        }
    }

    private suspend fun recoverPersistedWallet(generation: Long, requestProgress: (String, () -> Boolean) -> Unit) {
        if (persistableWalletProvider.getPersistableWallet() == null) return
        val accounts = awaitWithoutReset(accountDataSource.allAccounts, generation) ?: return
        val initialOwner = accounts.firstOrNull { it.isSelected }
        val reconciled = reviveAccountWorkers(accounts, generation)
        if (ownsRecovery(generation)) {
            val removalsReconciled = accounts.isNotEmpty() && attemptRemovalReconciliation {
                reconcileRemovalNotices(generation)
            }
            val owner = initialOwner ?: awaitWithoutReset(accountDataSource.selectedAccount, generation)
            if (owner != null && ownsRecovery(generation)) {
                val checked = recoverBroadcast(owner, generation, requestProgress)
                val allChecksPassed = checked && reconciled && removalsReconciled
                if (allChecksPassed && ownsRecovery(generation)) {
                    lastRun = generation to TimeSource.Monotonic.markNow()
                }
            }
        }
    }

    private fun ownsRecovery(generation: Long): Boolean =
        !resetPending.value && MigrationScheduler.walletWakeVersion() == generation

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T : Any> awaitWithoutReset(values: Flow<T?>, generation: Long): T? =
        combine(resetPending, MigrationScheduler.walletWakeVersions) { pending, current ->
            !pending && current == generation
        }.flatMapLatest { current ->
            if (current) values.filterNotNull() else flowOf(null)
        }.first()

    private suspend fun reconcileRemovalNotices(generation: Long): Boolean =
        withContext(Dispatchers.IO) {
            val pending = MigrationWorkerHeartbeat.accountKeyIds(context)
                .filter { MigrationWorkerHeartbeat.removalPending(context, it) }
            if (pending.isEmpty()) return@withContext true
            MigrationDriveOnce.tryDrive {
                walletTransport.withStableEndpoint {
                    val engine = synchronizerProvider.synchronizer.value ?: return@withStableEndpoint false
                    val ownsAccountRead = {
                        ownsRecovery(generation) && synchronizerProvider.isCurrentEngine(engine) &&
                            !walletTransport.isRetired(engine)
                    }
                    if (!ownsAccountRead()) return@withStableEndpoint false
                    val accounts = withTimeoutOrNull(2.seconds) { engine.getAccounts() }
                        ?.takeIf { it.isNotEmpty() } ?: return@withStableEndpoint false
                    val accountKeys = accounts.map { it.accountUuid.toStorageKeyId() }.toSet()
                    pending.fold(true) { allReconciled, owner ->
                        val reconciled = attemptRemovalReconciliation {
                            reconcileRemoval(owner, survives = owner in accountKeys, ownsAccountRead = ownsAccountRead)
                        }
                        allReconciled && reconciled
                    }
                }
            } == true
        }

    private suspend fun reconcileRemoval(owner: String, survives: Boolean, ownsAccountRead: () -> Boolean): Boolean {
        val retiring = MigrationAccountRetirement.blocks(owner) && !MigrationAccountRetirement.isRemoved(owner)
        return when {
            !ownsAccountRead() || retiring -> false
            !MigrationWorkerHeartbeat.removalPending(context, owner) -> true
            else -> {
                if (!survives) {
                    migrationNotifier.cancel(owner)
                    val cancelled = withTimeoutOrNull(5.seconds) {
                        cancelRemovedWake(owner)
                        true
                    }
                    if (cancelled != true || !ownsAccountRead()) return false
                    // A receiver that already read the wake finishes posting before this dismissal.
                    synchronized(MigrationAccountRetirement) { migrationNotifier.cancelStepDue(owner) }
                    if (ownsAccountRead()) {
                        MigrationCompletionAlerts.clear(context, owner)
                        pendingMigrationTorFailureStorageProvider.eraseAccountRecovery(owner)
                    }
                }
                ownsAccountRead().also { current ->
                    if (current) MigrationWorkerHeartbeat.clearRemovalPending(context, owner)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // A transient failure stays with the owner that could not be restored.
    private suspend fun reviveAccountWorkers(accounts: List<WalletAccount>, generation: Long): Boolean {
        // The process-scoped driver accelerates committed migrations. WorkManager keeps the same work
        // alive after process death, reboot or an update. Recover both for every spendable account.
        var reconciled = true
        for (account in accounts.filter { it.isSpendable }) {
            try {
                val accountKey = account.sdkAccount.accountUuid.toStorageKeyId()
                val wakeVersion = MigrationScheduler.wakeVersion(accountKey, generation)
                    ?.takeUnless { resetPending.value } ?: return false
                val sdk = getOrchardMigrationSdk.fromHydratedAccounts(accountKey)
                if (sdk == null) {
                    reconciled = false
                    continue
                }
                if (sdk.getMigrationStateUnreconciled() is MigrationState.InProgress && ownsRecovery(generation)) {
                    reconciled = reviveScheduledWorker(accountKey, wakeVersion, sdk, generation) && reconciled
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                migrationLog("MigrationRecovery: account worker unavailable (${e.javaClass.simpleName}).")
                reconciled = false
            }
        }
        return reconciled
    }

    private suspend fun reviveScheduledWorker(
        accountKey: String,
        wakeVersion: Long,
        sdk: OrchardMigrationSdk,
        generation: Long,
    ): Boolean {
        val wakeAdmitted = MigrationCompletionAlerts.prepareRecoveryWake(context, sdk, accountKey) {
            ownsRecovery(generation) && MigrationScheduler.wakeVersion(accountKey) == wakeVersion
        }
        if (!wakeAdmitted) return false
        migrationLiveDriver.startIfNotRunning(accountKey)
        val state = getWorkerRunState(accountKey)
        val stillAdmitted = ownsRecovery(generation) && MigrationScheduler.wakeVersion(accountKey) == wakeVersion
        if (stillAdmitted) {
            when (state) {
                MigrationWorkerRunState.ABSENT -> scheduleNow(accountKey, wakeVersion)
                MigrationWorkerRunState.SCHEDULED -> reconcileScheduledWake(accountKey, wakeVersion)
                MigrationWorkerRunState.RUNNING -> Unit
            }
        }
        return stillAdmitted
    }

    private suspend fun recoverBroadcast(
        owner: WalletAccount,
        generation: Long,
        requestProgress: (String, () -> Boolean) -> Unit,
    ): Boolean {
        val ownerKey = owner.sdkAccount.accountUuid.toStorageKeyId()
        if (!ownsRecovery(generation) ||
            pendingMigrationTorFailureStorageProvider.readRecovery(ownerKey) == null
        ) return true
        val selection = accountDataSource.confirmSelection(owner)
        return MigrationDriveOnce.tryDrive {
            val samePlan = MigrationDriveOnce.captureRecoveryPlan(ownerKey)
            val permits = {
                ownsRecovery(generation) && samePlan() && !MigrationAccountRetirement.blocks(ownerKey)
            }
            val recovery = pendingMigrationTorFailureStorageProvider.readRecovery(ownerKey)
            if (permits() && recovery != null) {
                recoverPendingBroadcast(
                    ownerKey, recovery, permits, { selection?.canOperate() == true }, requestProgress,
                )
            }
            true
        } ?: false
    }

    private suspend fun recoverPendingBroadcast(
        ownerKey: String,
        recovery: MigrationBroadcastRecovery,
        permits: () -> Boolean,
        isOwnSelection: () -> Boolean,
        requestProgress: (String, () -> Boolean) -> Unit,
    ) {
        val sdk = getOrchardMigrationSdk.fromHydratedAccounts(ownerKey) ?: return
        val states = sdk.getMigrationTransferStates() ?: return
        // A proved row may still wait at the scan tip while the SDK can broadcast at its estimate.
        val awaitsSchedule = states.transfers.any {
            it.isProved && !it.isSent && it.blocker == MigrationBlocker.SCHEDULE
        }
        val estimatedTip = if (awaitsSchedule) sdk.estimatedChainTip() else states.tipHeight
        if (permits()) {
            when {
                recovery.isResolved(states) -> {
                    MigrationDriveOnce.retireRecoveryPlan(ownerKey)
                    migrationNotifier.cancelTorFailure(ownerKey)
                    pendingMigrationTorFailureStorageProvider.writeRecovery(ownerKey, null)
                }

                states.transfers.any { recovery.permitsRetry(it) && it.mayOfferBroadcastRetry(estimatedTip) } -> {
                    val canDeliver = { permits() && isOwnSelection() }
                    if (canDeliver()) {
                        migrationLog("MigrationRecovery: a held broadcast is ready for explicit recovery.")
                        requestProgress(ownerKey, canDeliver)
                    }
                }
            }
        }
    }

    companion object {
        private val RUN_THROTTLE: Duration = 10_000.milliseconds

        private val recoveryMutex = Mutex()

        @Volatile
        private var lastRun: Pair<Long, TimeSource.Monotonic.ValueTimeMark>? = null

        /** Tests run in one JVM — reset the shared throttle between them. */
        internal fun resetRunThrottleForTests() {
            lastRun = null
        }
    }
}

@Suppress("TooGenericExceptionCaught") // Keep this maintenance failure separate from surviving account recovery.
private suspend fun attemptRemovalReconciliation(block: suspend () -> Boolean): Boolean = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    migrationLog("MigrationRecovery: removed-account cleanup unavailable (${e.javaClass.simpleName}).")
    false
}

/**
 * What the migration worker's unique work is doing right now, distinguishing [SCHEDULED] (a
 * worker run is already armed for later — nothing to do here; the live driver, started
 * unconditionally whenever a migration is in progress, covers acceleration) from [RUNNING]
 * (already executing — also nothing to do) and [ABSENT] (needs reviving).
 * The sync and app-open recovery paths reconcile the fallback of a scheduled worker.
 */
enum class MigrationWorkerRunState { RUNNING, SCHEDULED, ABSENT }

/**
 * Production implementation of the migration-worker run-state check — reads WorkManager unique
 * work state (per-account unique work name). Extracted so [CheckMigrationRecoveryUseCase] tests
 * can supply a lambda stub instead of needing a real WorkManager context (unit tests can't
 * initialise WorkManager).
 */
internal suspend fun migrationWorkerRunState(context: Context, accountKeyId: String): MigrationWorkerRunState {
    val infos =
        withContext(Dispatchers.IO) {
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(
                    MigrationScheduler.workId(accountKeyId)
                ).get()
        }
    return when {
        infos.any { it.state == WorkInfo.State.RUNNING } -> MigrationWorkerRunState.RUNNING
        infos.any { it.state == WorkInfo.State.ENQUEUED } -> MigrationWorkerRunState.SCHEDULED
        else -> MigrationWorkerRunState.ABSENT
    }
}
