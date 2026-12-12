package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.recoveryIdentity
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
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
    private val walletWriteAccess: WalletWriteAccess,
) {
    internal class Attempt {
        var retirement: Any? = null
    }

    private data class PendingCleanup(
        val retirement: Any,
        val wallet: Long,
        val recovery: MigrationBroadcastRecovery?,
        val clearJournal: Boolean,
        val rows: List<MigrationTransferState>?,
        val sameRetirement: () -> Boolean,
        var appCleanupPending: Boolean = true,
    )

    private enum class CleanupResult { FINISHED, SUPERSEDED, REFUSED }

    private val pendingCleanup = mutableMapOf<String, PendingCleanup>()
    private val predecessorJournals = mutableMapOf<String, MigrationBroadcastRecovery>()

    suspend operator fun invoke(): Boolean {
        val accountKeyId =
            accountDataSource
                .getSelectedAccount()
                .sdkAccount.accountUuid
                .toStorageKeyId()
        return restart(accountKeyId, Attempt(), permits = { true }, onBusy = { false }) { true }
    }

    suspend operator fun invoke(accountKeyId: String, permits: () -> Boolean = { true }): Boolean =
        restart(accountKeyId, Attempt(), permits) { true }

    internal suspend fun restartReviewed(
        owner: String,
        rows: List<MigrationTransferState>?,
        attempt: Attempt,
        permits: () -> Boolean,
    ): Boolean = restart(owner, attempt, permits) { it == rows }

    private suspend fun restart(
        owner: String,
        attempt: Attempt,
        permits: () -> Boolean,
        onBusy: () -> Boolean = {
            error("A migration step is still in progress. Try restarting again when it finishes.")
        },
        matchesPlan: (List<MigrationTransferState>?) -> Boolean,
    ): Boolean {
        if (!permits()) return false
        return drive.withExclusiveAccess(owner) {
            val wallet = walletWriteAccess.token()
            val selection = accountDataSource.allAccounts.value
                ?.firstOrNull { it.isSelected && it.sdkAccount.accountUuid.toStorageKeyId() == owner }
                ?.let { accountDataSource.confirmSelection(it) }
            if (selection == null) {
                false
            } else {
                val canProceed = {
                    permits() &&
                        walletWriteAccess.permits(wallet) &&
                        drive.permitsForeground(owner) &&
                        selection.canOperate()
                }
                clearAndStop(owner, attempt, wallet, canProceed, matchesPlan)
            }
        } ?: onBusy()
    }

    private suspend fun clearAndStop(
        accountKeyId: String,
        attempt: Attempt,
        wallet: Long,
        canProceed: () -> Boolean,
        matchesPlan: (List<MigrationTransferState>?) -> Boolean,
    ): Boolean {
        val sdk = getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId)
        currentCoroutineContext().ensureActive()
        val pending = pendingCleanup[accountKeyId]
        val ownsRetirement = attempt.retirement == null || pending?.retirement === attempt.retirement
        if (!canProceed() || !ownsRetirement) return false
        checkNotNull(sdk) { "Migration account is unavailable" }
        val cleanup = pending?.let { retryCleanup(accountKeyId, sdk, it, attempt, canProceed) }
        return when {
            cleanup == CleanupResult.FINISHED -> true
            cleanup == CleanupResult.REFUSED || attempt.retirement != null -> false
            else -> clearReviewedPlan(accountKeyId, sdk, wallet, attempt, canProceed, matchesPlan)
        }
    }

    private suspend fun clearReviewedPlan(
        owner: String,
        sdk: OrchardMigrationSdk,
        wallet: Long,
        attempt: Attempt,
        canProceed: () -> Boolean,
        matchesPlan: (List<MigrationTransferState>?) -> Boolean,
    ): Boolean {
        val rows = sdk.getMigrationTransferStates()?.reviewedRows()
        if (!matchesPlan(rows)) return false
        val recovery = pendingMigrationTorFailureStorageProvider.readRecovery(owner)
        currentCoroutineContext().ensureActive()
        // Once native erasure starts, finish the app cleanup even if the screen closes.
        return withContext(NonCancellable) {
            if (!canProceed()) return@withContext false
            MigrationDriveOnce.retireRecoveryPlan(owner)
            sdk.clearMigration()
            val retirement = Any()
            attempt.retirement = retirement
            val sameRetirement = MigrationDriveOnce.captureRecoveryPlan(owner)
            // A successor retirement cannot erase the predecessor's unresolved broadcast record.
            val clearJournal = canClearJournal(owner, recovery, rows)
            val cleanup = PendingCleanup(retirement, wallet, recovery, clearJournal, rows, sameRetirement)
            pendingCleanup[owner] = cleanup
            finishCleanup(owner, cleanup, recovery)
            true
        }
    }

    private suspend fun retryCleanup(
        owner: String,
        sdk: OrchardMigrationSdk,
        cleanup: PendingCleanup,
        attempt: Attempt,
        canProceed: () -> Boolean,
    ): CleanupResult {
        val recovery = pendingMigrationTorFailureStorageProvider.readRecovery(owner)
        val sameJournal = recovery == null || recovery == cleanup.recovery
        val state = sdk.getMigrationStateUnreconciled()
        val sameRetiredPlan = when (state) {
            MigrationState.NotStarted -> true
            is MigrationState.RequiresAttention -> state.reason == AttentionReason.TransferExpired &&
                sdk.getMigrationTransferStates()?.reviewedRows() == cleanup.rows
            else -> false
        }
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            if (!canProceed()) return@withContext CleanupResult.REFUSED
            val ownsRetirement = walletWriteAccess.permits(cleanup.wallet) && cleanup.sameRetirement()
            if (!ownsRetirement || !sameRetiredPlan || !sameJournal) {
                if (recovery != null && recovery == cleanup.recovery) predecessorJournals[owner] = recovery
                pendingCleanup.remove(owner)
                return@withContext CleanupResult.SUPERSEDED
            }
            attempt.retirement = cleanup.retirement
            finishCleanup(owner, cleanup, recovery)
            CleanupResult.FINISHED
        }
    }

    private fun canClearJournal(
        owner: String,
        recovery: MigrationBroadcastRecovery?,
        rows: List<MigrationTransferState>?,
    ): Boolean {
        if (recovery == predecessorJournals[owner]) return false
        predecessorJournals.remove(owner)
        val transfer = recovery?.transfer
        return transfer == null || rows.orEmpty().any { it.recoveryIdentity() == transfer }
    }

    private suspend fun finishCleanup(
        owner: String,
        cleanup: PendingCleanup,
        recovery: MigrationBroadcastRecovery?,
    ) {
        if (cleanup.appCleanupPending) {
            clearAppState(owner)
            cleanup.appCleanupPending = false
        }
        if (cleanup.clearJournal && recovery != null) {
            pendingMigrationTorFailureStorageProvider.retireRecovery(owner)
        }
        pendingCleanup.remove(owner)
    }

    private suspend fun clearAppState(accountKeyId: String) {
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
    }
}
