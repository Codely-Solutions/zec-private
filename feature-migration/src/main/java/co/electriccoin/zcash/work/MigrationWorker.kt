package co.electriccoin.zcash.work

import android.content.Context
import androidx.annotation.Keep
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationSdkLookup
import kotlinx.coroutines.CancellationException
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * The single migration execution worker — the app-side half of the engine-driven loop
 * (spec: 2026-07-30-engine-state-machine-adoption-design.md).
 *
 * A thin WorkManager wrapper around [MigrationDriveOnce] — the shared "what now, do it, re-arm"
 * decision-and-execution logic lives there so a future live-process driver can call the exact same
 * logic without ever executing concurrently with this worker (both share [MigrationDriveOnce]'s
 * process-wide lock). This class only supplies WorkManager-specific plumbing: resolving the
 * account/SDK, translating [DriveOnceResult] into [Result], and the kill-switch/not-ready retry
 * handling around SDK lookup.
 */
@Keep
class MigrationWorker(
    context: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(context, workerParameters),
    KoinComponent {
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase by inject()
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase by inject()
    private val migrationNotifier: MigrationNotifier by inject()
    private val migrationDriveOnce: MigrationDriveOnce by inject()

    private suspend fun captureOwner(): MigrationWakeOwner? {
        val wallet = MigrationScheduler.captureWalletWake(applicationContext) ?: return null
        val accountKeyId =
            inputData.getString(MigrationScheduler.KEY_ACCOUNT_KEY_ID)
                ?: getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId().also {
                    migrationLog(
                        "Worker: no accountKeyId in inputData — falling back to selected account $it " +
                            "(pre-upgrade job)"
                    )
                }

        return MigrationScheduler.captureAccountWake(applicationContext, accountKeyId, wallet)
    }

    // The SDK and scheduler expose different exception types after a possibly accepted transaction.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): Result {
        val owner = captureOwner() ?: return Result.success()
        return try {
            drive(owner.key, owner)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A native call may have succeeded before throwing. Resume from the same engine's
            // persisted next step after backoff. Never retry a legacy unbound job on another account.
            if (inputData.getString(MigrationScheduler.KEY_ACCOUNT_KEY_ID) == null) throw failure
            migrationLog("Migration worker interrupted. Rechecking the scheduled account after backoff.")
            if (MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {}) {
                Result.retry()
            } else {
                Result.success()
            }
        }
    }

    private suspend fun drive(accountKeyId: String, owner: MigrationWakeOwner): Result {
        return when (val lookup = getOrchardMigrationSdk.lookup(accountKeyId)) {
            is MigrationSdkLookup.Ready -> {
                val canDrive = MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {
                    migrationNotifier.cancelStepDue(accountKeyId)
                }
                if (canDrive) driveReady(lookup.sdk, accountKeyId, owner)
                Result.success()
            }

            MigrationSdkLookup.NotReady -> {
                // Keep the fallback active while account hydration prevents the worker from driving.
                migrationLog("Worker: SDK not ready — retrying via WorkManager backoff.")
                val canRetry = MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {}
                if (canRetry) Result.retry() else Result.success()
            }

            MigrationSdkLookup.Gone -> {
                // A verified missing account ends its own worker chain.
                migrationLog("Worker: account gone — cancelling the migration work chain.")
                MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {
                    MigrationScheduler(applicationContext).cancel(accountKeyId)
                    migrationNotifier.cancelStepDue(accountKeyId)
                    migrationNotifier.cancel(accountKeyId)
                }
                Result.success()
            }
        }
    }

    private suspend fun driveReady(sdk: OrchardMigrationSdk, accountKeyId: String, owner: MigrationWakeOwner) {
        val current = { MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {} }
        when (val result = migrationDriveOnce.run(sdk, accountKeyId, permitsWake = current)) {
            is DriveOnceResult.ReArmed -> {
                // Already re-armed the WorkManager chain inside run() — nothing more to do.
            }

            is DriveOnceResult.LockBusy -> {
                // Preserve the chain if this worker lost the drive lock before running a step.
                MigrationScheduler.whileWalletWorkAvailable(applicationContext, owner) {
                    // A worker can start after a live driver retired or replaced its wake.
                    if (MigrationWorkerHeartbeat.wakeId(applicationContext, accountKeyId) == id.toString()) {
                        MigrationScheduler(applicationContext).schedule(accountKeyId, result.retryDelay)
                    }
                }
            }

            DriveOnceResult.Terminal -> {
                // Complete, or a terminal-until-user-acts state — the chain intentionally ends
                // here, matching today's behavior exactly.
            }
        }
    }
}
