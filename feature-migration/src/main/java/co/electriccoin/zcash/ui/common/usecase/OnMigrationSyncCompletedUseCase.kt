package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationScheduler
import kotlin.time.Duration.Companion.seconds

/** Record the foreground sync before a migration broadcast can use an older quiet gap. */
class OnMigrationSyncCompletedUseCase(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val lastNetworkActivity: LastNetworkActivityStorageProvider,
    private val migrationNotifier: MigrationNotifier,
    private val migrationScheduler: MigrationScheduler,
    private val context: Context,
    private val drive: MigrationDriveOnce,
    private val walletWriteAccess: WalletWriteAccess,
) {
    suspend operator fun invoke(accountKeys: List<String>, isCurrentEngine: () -> Boolean = { true }) {
        val owner = walletWriteAccess.token()
        val permits = { isCurrentEngine() && !drive.isResetPending() && walletWriteAccess.permits(owner) }
        if (!permits()) return
        lastNetworkActivity.rememberSync()
        var stamped = false
        suspend fun persistOnce() {
            if (!stamped && permits()) {
                stamped = true
                stampSync()
            }
        }
        // A worker must not enter between an idle account and a later account's active plan.
        drive.withIdleDrive {
            if (accountKeys.isEmpty()) walletWriteAccess.write(owner) { persistOnce() }
            for (key in accountKeys) {
                if (!permits()) break
                walletWriteAccess.write(owner) {
                    if (permits()) reconcileAccount(key, permits, ::persistOnce)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun reconcileAccount(
        key: String,
        permits: () -> Boolean,
        persistOnce: suspend () -> Unit,
    ) {
        try {
            val sdk = getOrchardMigrationSdk.fromHydratedAccounts(key)
            if (!permits()) return
            if (sdk == null) return persistOnce()
            if (sdk.getMigrationStateUnreconciled() is MigrationState.InProgress) {
                persistOnce()
                if (permits()) finalizePlan(sdk, key, permits)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            persistOnce()
            migrationLog("Migration sync reconciliation failed for one account.")
        }
    }

    private suspend fun stampSync() {
        try {
            lastNetworkActivity.stampNow()
        } catch (_: java.io.IOException) {
            // The provider also remembers the sync in memory. Local recovery can still proceed.
            migrationLog("Failed to persist migration sync time.")
        }
    }

    private suspend fun finalizePlan(sdk: OrchardMigrationSdk, accountKeyId: String, stillOwns: () -> Boolean) {
        val proved = sdk.finalizeReadyTransfers()
        if (!stillOwns()) return
        val invalidated = sdk.reconcileInvalidations()
        if (stillOwns()) {
            migrationLog("ForegroundHook: SYNCED — proved=$proved, invalidated=$invalidated")
            if (invalidated) {
                migrationNotifier.notifyMigrationPlanInvalid(accountKeyId)
                migrationScheduler.cancel(accountKeyId)
            } else {
                reconcileWorkerWake(sdk, accountKeyId, stillOwns)
            }
        }
    }

    private suspend fun reconcileWorkerWake(
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        stillOwns: () -> Boolean,
    ) {
        // Worker revival: this hook fires exactly when the wallet is provably up and synced — the
        // one moment a dead self-rechaining worker (process killed mid-run, app update consumed
        // the restored job before the SDK was ready) can be safely re-armed. The worker has NO
        // other reviver besides the app-open recovery pass (which can race a cold start; this
        // cannot): its re-arm only ever happens at the end of its own run, and its due alarms
        // don't survive a reinstall/update, so a package update mid-plan otherwise silently kills
        // all future runs (observed live: the 9th transfer proved and due, with no job left
        // anywhere to send it).
        // getMigrationStateUnreconciled(), not getMigrationState(): reconcileInvalidations() just
        // above already ran the real reconcile pass for this SYNCED transition (2026-08-07 read/
        // write-separation design — only rows 10-11's mutations, not this gate, need to reconcile),
        // so re-deriving state here needs no second mark-mined write-back of its own.
        if (sdk.getMigrationStateUnreconciled() is MigrationState.InProgress) {
            if (!isMigrationWorkerActiveInWorkManager(context, accountKeyId) && stillOwns()) {
                migrationLog("ForegroundHook: migration worker absent with a live plan — re-arming.")
                migrationScheduler.schedule(accountKeyId, 60.seconds)
            }
        }
    }
}
