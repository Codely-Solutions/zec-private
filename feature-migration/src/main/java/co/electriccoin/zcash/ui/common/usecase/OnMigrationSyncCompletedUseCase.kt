package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationCompletionAlerts
import co.electriccoin.zcash.work.MigrationScheduler
import kotlin.time.Duration.Companion.seconds

/**
 * Called on every foreground Status.SYNCED transition while a migration plan is active.
 * Finalizes any transfers whose funding note became witnessed since the last sync, then
 * checks for invalidations — if any, notifies the user and cancels the background worker
 * chain. The synchronizer provider records wallet-wide network activity before invoking this hook.
 */
class OnMigrationSyncCompletedUseCase(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val migrationNotifier: MigrationNotifier,
    private val migrationScheduler: MigrationScheduler,
    private val context: Context,
    private val drive: MigrationDriveOnce,
    private val walletTransport: WalletTransportAccess,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) {
    suspend operator fun invoke(accountKeyId: String, isCurrent: () -> Boolean = { true }) {
        val wallet = walletWriteAccess.token()
        val permits = {
            isCurrent() && walletWriteAccess.permits(wallet) && drive.permitsForeground(accountKeyId)
        }
        drive.withIdleDrive {
            walletTransport.withStableEndpoint {
                walletWriteAccess.write(wallet) {
                    if (permits()) reconcileAfterSync(accountKeyId, permits)
                }
            }
        }
    }

    private suspend fun reconcileAfterSync(accountKeyId: String, isCurrent: () -> Boolean) {
        val sdk = getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId)?.takeIf {
            isCurrent() && it.getMigrationStateUnreconciled() is MigrationState.InProgress && isCurrent()
        } ?: return
        val proved = sdk.finalizeReadyTransfers()
        if (!isCurrent()) return
        val invalidated = sdk.reconcileInvalidations()
        migrationLog("ForegroundHook: SYNCED — proved=$proved, invalidated=$invalidated")
        if (invalidated && isCurrent()) {
            migrationNotifier.notifyMigrationPlanInvalid(accountKeyId)
            migrationScheduler.cancel(accountKeyId)
        } else if (isCurrent()) {
            reconcileWorkerWake(sdk, accountKeyId, isCurrent)
        }
    }

    private suspend fun reconcileWorkerWake(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        isCurrent: () -> Boolean,
    ) {
        // The worker may have committed just before the scheduling process stopped.
        val wakeVersion = MigrationScheduler.wakeVersion(accountKeyId)
        if (sdk.getMigrationStateUnreconciled() is MigrationState.InProgress) {
            MigrationCompletionAlerts.rearmIfActive(context, sdk, accountKeyId, isCurrent)
            val state = migrationWorkerRunState(context, accountKeyId)
            if (isCurrent()) {
                when (state) {
                    MigrationWorkerRunState.ABSENT ->
                        migrationScheduler.scheduleIfMissing(accountKeyId, 60.seconds, wakeVersion)
                    MigrationWorkerRunState.SCHEDULED ->
                        migrationScheduler.reconcileScheduledWake(accountKeyId, wakeVersion)
                    MigrationWorkerRunState.RUNNING -> Unit
                }
            }
        }
    }
}
