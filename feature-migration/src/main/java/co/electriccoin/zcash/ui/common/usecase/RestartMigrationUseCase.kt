package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Resets the selected account's stuck migration for the user-facing "Restart Migration" flow.
 * Clears the persisted run and every piece of app-side state that references it, so the home
 * banner returns to a clean "Migrate now" and the user re-enters the normal migration flow. This
 * is the production promotion of the former debug-only restart orchestration (see
 * `MigrationDebugActionsImpl.restartMigration()`, which now delegates here); idempotent and safe
 * when nothing is scheduled.
 */
class RestartMigrationUseCase(
    private val accountDataSource: AccountDataSource,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val migrationScheduler: MigrationScheduler,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val restartMigrationScheduleRepository: RestartMigrationScheduleRepository,
    private val pendingKeystoneMigrationPcztsRepository: PendingKeystoneMigrationPcztsRepository,
    private val migrationNotifier: MigrationNotifier,
    private val migrationLiveDriver: MigrationLiveDriver,
    private val migrationTransferStateRepository: MigrationTransferStateRepository,
    private val drive: MigrationDriveOnce,
    private val pendingSchedule: PendingMigrationScheduleRepository,
) {
    suspend operator fun invoke() {
        val accountKeyId =
            accountDataSource
                .getSelectedAccount()
                .sdkAccount.accountUuid
                .toStorageKeyId()
        invoke(accountKeyId)
    }

    suspend operator fun invoke(accountKeyId: String, permits: () -> Boolean = { true }): Boolean =
        restart(accountKeyId, permits) { true }

    internal suspend fun restartReviewed(
        owner: String,
        rows: List<MigrationTransferState>?,
        permits: () -> Boolean,
    ): Boolean = restart(owner, permits) { sdk -> sdk.getMigrationTransferStates()?.reviewedRows() == rows }

    private suspend fun restart(
        owner: String,
        permits: () -> Boolean,
        matchesPlan: suspend (OrchardMigrationSdk) -> Boolean,
    ): Boolean {
        if (!permits()) return false
        return checkNotNull(drive.withExclusiveAccess(owner) { clearAndStop(owner, permits, matchesPlan) }) {
            "A migration step is still in progress. Try restarting again when it finishes."
        }
    }

    private suspend fun clearAndStop(
        accountKeyId: String,
        permits: () -> Boolean,
        matchesPlan: suspend (OrchardMigrationSdk) -> Boolean,
    ): Boolean {
        val sdk = getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId)
        currentCoroutineContext().ensureActive()
        if (!permits()) return false
        checkNotNull(sdk) { "Migration account is unavailable" }
        check(drive.permitsForeground(accountKeyId)) { "The migration is no longer current" }
        val reviewedPlanMatches = matchesPlan(sdk)
        currentCoroutineContext().ensureActive()
        // Once native erasure starts, finish the app cleanup even if the screen closes.
        return withContext(NonCancellable) {
            if (reviewedPlanMatches && permits() && drive.permitsForeground(accountKeyId)) {
                clearCommittedPlan(accountKeyId, sdk)
                true
            } else {
                false
            }
        }
    }

    private suspend fun clearCommittedPlan(accountKeyId: String, sdk: OrchardMigrationSdk) {
        MigrationDriveOnce.retireRecoveryPlan(accountKeyId)
        sdk.clearMigration()
        restartMigrationScheduleRepository.clearOwner(accountKeyId)
        pendingSchedule.peek(accountKeyId)?.let { pendingSchedule.clear(accountKeyId, it) }
        pendingKeystoneMigrationPcztsRepository.peek(accountKeyId)?.let {
            pendingKeystoneMigrationPcztsRepository.clear(accountKeyId, it)
        }
        // Cancel the self-rechaining background worker chain for a run that no longer exists.
        // Cascades to the dead-man's-switch alarm (MigrationDueAlarmScheduler) and the worker
        // heartbeat too — see MigrationScheduler.cancel()'s own kdoc.
        migrationScheduler.cancel(accountKeyId)
        // Drain the loop's last display read before clearing the readout for the deleted run.
        migrationLiveDriver.stopAndJoin(accountKeyId)
        // The home banner (and Progress, if open) would otherwise keep showing the deleted run's
        // last-published readout until something else happens to republish — see
        // MigrationTransferStateRepository.clear()'s own kdoc for why this alone is enough to
        // trigger an immediate fresh read for any active observer.
        migrationTransferStateRepository.clear(accountKeyId)
        // Dismiss any migration notification whose tap routes into the deleted run.
        migrationNotifier.cancel(accountKeyId)
        migrationNotifier.cancelStepDue(accountKeyId)
        try {
            pendingMigrationTorFailureStorageProvider.store(accountKeyId, false)
        } catch (e: IOException) {
            migrationLog("Migration restart Tor reminder write failed (${e.javaClass.simpleName}).")
        }
    }
}
