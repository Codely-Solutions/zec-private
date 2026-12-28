package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Repairs previously scheduled work for all spendable accounts when the app starts.
 * The authenticated wallet graph also presents the selected account's pending Tor failure.
 * Each completed phase has its own throttle and stops when Reset withdraws wallet access.
 */
class CheckMigrationRecoveryUseCase(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val accountDataSource: AccountDataSource,
    private val context: Context,
    private val migrationLiveDriver: MigrationLiveDriver,
    private val migrationTor: IsMigrationTorEnabledStorageProvider,
    /** Extracted for testability — production default checks WorkManager. */
    private val getWorkerRunState: suspend (String) -> MigrationWorkerRunState = {
        migrationWorkerRunState(context, it)
    },
    /**
     * Extracted for testability — production default enqueues an immediate WorkManager run
     * (`Duration.ZERO`), replacing whatever delay the worker last armed for itself.
     */
    private val scheduleNow: (suspend (String) -> Unit)? = null,
    private val isResetPending: () -> Boolean = { ResetProgressStore.hasPendingMarker(context) },
    private val resetPending: Flow<Boolean> = flowOf(false),
) {
    private val recovery = Mutex()
    private var lastWorkerRepair: TimeSource.Monotonic.ValueTimeMark? = null
    private var lastPresentation: TimeSource.Monotonic.ValueTimeMark? = null

    suspend operator fun invoke(
        canPresent: () -> Boolean,
        offerProgress: suspend (String) -> Boolean,
    ) {
        if (canPresent()) recover { presentTorFailure(canPresent, offerProgress) }
    }

    suspend fun repairScheduledWork() = recover(present = null)

    internal suspend fun awaitIdle() = recovery.withLock { Unit }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun recover(present: (suspend () -> Boolean)?) = recovery.withLock {
        val repairWorkers = canRun(lastWorkerRepair)
        val presentIfDue = present?.takeIf { canRun(lastPresentation) }
        if (isResetPending() || (!repairWorkers && presentIfDue == null)) return@withLock
        try {
            if (persistableWalletProvider.getPersistableWallet() == null || isResetPending()) return@withLock
            if (repairWorkers) {
                val complete = reviveWalletWorkers()
                if (isResetPending()) return@withLock
                if (complete) lastWorkerRepair = TimeSource.Monotonic.markNow()
            }
            if (presentIfDue?.invoke() == true && !isResetPending()) {
                lastPresentation = TimeSource.Monotonic.markNow()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("MigrationRecovery: wallet state unavailable (${e.javaClass.simpleName}).")
        }
    }

    private fun canRun(last: TimeSource.Monotonic.ValueTimeMark?) =
        last == null || last.elapsedNow() >= RUN_THROTTLE

    private suspend fun presentTorFailure(
        canPresent: () -> Boolean,
        offerProgress: suspend (String) -> Boolean,
    ): Boolean {
        val owner = selectedOwner() ?: return false
        val ownsPresentation = { canPresent() && !isResetPending() && selectedOwner() == owner }
        val mayCheck = ownsPresentation() && pendingMigrationTorFailureStorageProvider.get(owner)
        val state = if (mayCheck && migrationTor.get(owner) && ownsPresentation()) {
            getOrchardMigrationSdk.fromHydratedAccounts(owner)?.getMigrationTransferStates()
        } else {
            null
        }
        val unsent = state?.transfers?.filterNot { it.isSent }.orEmpty()
        return when {
            state == null || !ownsPresentation() -> false
            // The legacy flag has no plan identity. Show progress without starting a send.
            unsent.any { it.action == MigrationNextAction.BROADCAST } -> offerProgress(owner)
            unsent.any { it.isProved } -> false
            else -> {
                pendingMigrationTorFailureStorageProvider.store(owner, false)
                true
            }
        }
    }

    private fun selectedOwner() =
        accountDataSource.allAccounts.value?.firstOrNull { it.isSelected && it.isSpendable }
            ?.sdkAccount?.accountUuid?.toStorageKeyId()

    @Suppress("TooGenericExceptionCaught") // SDK and WorkManager failures are independent for each account.
    private suspend fun reviveWalletWorkers(): Boolean {
        // Reconcile every spendable account with live engine state, including workers lost on restart.
        val owners = combine(accountDataSource.membership, resetPending) { roster, resetting ->
            if (resetting) emptyList() else roster?.spendableIds
        }.filterNotNull().first()
        var complete = true
        for (owner in owners) {
            if (isResetPending()) return false
            try {
                if (!reviveWorker(owner.toStorageKeyId())) complete = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                complete = false
                migrationLog("Migration recovery unavailable for one account.")
            }
        }
        return complete
    }

    private suspend fun reviveWorker(key: String): Boolean {
        val recover = MigrationScheduler(context).recoveryFor(key)
        val sdk = getOrchardMigrationSdk.forRegisteredOwner(key) ?: return false
        if (sdk.getMigrationStateUnreconciled() is MigrationState.InProgress && canRepair(key)) {
            migrationLiveDriver.startIfNotRunning(key)
            if (getWorkerRunState(key) == MigrationWorkerRunState.ABSENT && canRepair(key)) {
                migrationLog("MigrationRecovery: reviving the absent migration worker.")
                if (scheduleNow == null) recover() else scheduleNow.invoke(key)
            }
        }
        return true
    }

    private fun canRepair(key: String) = !isResetPending() &&
        accountDataSource.membership.value?.spendableIds?.any { it.toStorageKeyId() == key } == true

    companion object {
        private val RUN_THROTTLE: Duration = 10_000.milliseconds
    }
}

/**
 * Production implementation of the migration-worker active check — reads WorkManager unique work
 * state (per-account unique work name). Extracted so [CheckMigrationRecoveryUseCase] tests can
 * supply a lambda stub instead of needing a real WorkManager context (unit tests can't
 * initialise WorkManager).
 */
internal suspend fun isMigrationWorkerActiveInWorkManager(context: Context, accountKeyId: String): Boolean =
    withContext(Dispatchers.IO) {
        WorkManager
            .getInstance(context)
            .getWorkInfosForUniqueWork(
                MigrationScheduler.workId(accountKeyId)
            ).get()
    }.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

/**
 * What the migration worker's unique work is doing right now, distinguishing [SCHEDULED] (a
 * worker run is already armed for later — nothing to do here; the live driver, started
 * unconditionally whenever a migration is in progress, covers acceleration) from [RUNNING]
 * (already executing — also nothing to do) and [ABSENT] (needs reviving).
 * [isMigrationWorkerActiveInWorkManager] collapses the first two together, which is all
 * [OnMigrationSyncCompletedUseCase] needs; this finer state is what
 * [CheckMigrationRecoveryUseCase]'s app-open trigger needs.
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
