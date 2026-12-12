package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.workDataOf
import co.electriccoin.zcash.migration.BuildConfig
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.usecase.MigrationWorkerRunState
import co.electriccoin.zcash.ui.common.usecase.migrationWorkerRunState
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration

/**
 * No iOS-style margin/cadence-reset constants (first +30 min, then +6.5 h) are ported here on
 * purpose: unlike iOS's BGProcessingTask, [androidx.work.WorkManager.enqueueUniqueWork] with
 * [androidx.work.OneTimeWorkRequest.Builder.setInitialDelay] is driven directly and
 * deterministically from the SDK's authoritative `scheduledAt`/height-derived time — there's no
 * OS-level "best-effort earliest begin" uncertainty to buffer against. The real Android-side
 * timing risk is Doze/App-Standby deferral, and that's already handled by the overdue-recovery
 * self-healing path (`CheckMigrationRecoveryUseCase` + `hasOverdueTransfers()`), not by adding
 * scheduling margins here — except for the specific case where the app can't run in the
 * background at all (see [MigrationDueAlarmScheduler]), where an inexact-while-idle `AlarmManager`
 * alarm is armed/cancelled alongside the WorkManager job below purely to surface a "ready to send"
 * notification (spec §6.4), never to run the transfer itself.
 */
class MigrationScheduler(
    private val context: Context,
) {
    // Armed/cancelled alongside the WorkManager job below rather than threaded through every call
    // site separately — see MigrationDueAlarmScheduler's kdoc for why this needs its own
    // AlarmManager alarm instead of relying on the WorkManager job itself.
    private val migrationDueAlarmScheduler = MigrationDueAlarmScheduler(context)

    internal suspend fun scheduleAndAwait(accountKeyId: String, delay: Duration, expectedVersion: Long? = null) {
        val startsPlan = expectedVersion == null
        val enqueued = enqueueConfirmed(accountKeyId, delay, ExistingWorkPolicy.REPLACE, expectedVersion, startsPlan)
        check(enqueued || !startsPlan) { "Migration scheduling is paused" }
    }

    internal suspend fun scheduleIfMissing(
        accountKeyId: String,
        delay: Duration = Duration.ZERO,
        expectedVersion: Long? = null,
    ) {
        enqueueConfirmed(accountKeyId, delay, ExistingWorkPolicy.KEEP, expectedVersion)
    }

    internal suspend fun scheduleSuccessorAndAwait(
        accountKeyId: String,
        delay: Duration,
        version: Long,
        afterManualSubmission: Boolean = false,
    ): Unit = successorWrites.withLock {
        if (migrationResetPending(context) || wakeVersion(accountKeyId) != version) return@withLock
        val manager = WorkManager.getInstance(context)
        val work = manager.getWorkInfosForUniqueWork(workId(accountKeyId)).await()
        val scheduled = work.earliestScheduledWake().takeIf { afterManualSubmission }
        val pending = scheduled ?: work.firstOrNull { it.state == WorkInfo.State.BLOCKED }
        val retained = if (pending == null) {
            false
        } else {
            val existing = pending.toWake()
            val earlierDelay = pending.earlierDelay(existing, delay, afterManualSubmission)
            if (earlierDelay == null) {
                armFallback(accountKeyId, version) { existing }
                true
            } else {
                // Change the unstarted child while preserving its enqueue time and parent.
                val update = MigrationAccountRetirement.keepWake(accountKeyId) {
                    synchronized(wakeVersions) {
                        val valid = !migrationResetPending(context) && accountKeyId !in completedPlans &&
                            wakeVersion(accountKeyId) == version
                        if (valid) manager.updateWork(newWorkRequest(accountKeyId, earlierDelay, pending.id)) else null
                    }
                }?.await()
                if (update == WorkManager.UpdateResult.APPLIED_IMMEDIATELY) {
                    armFallback(accountKeyId, version) {
                        manager.getWorkInfoById(pending.id).await()
                            ?.takeIf { it.state == WorkInfo.State.BLOCKED || it.state == WorkInfo.State.ENQUEUED }
                            ?.toWake()
                    }
                }
                update != WorkManager.UpdateResult.NOT_APPLIED
            }
        }
        if (!retained) {
            // Keep the successor durable without cancelling a retiring worker that is still RUNNING.
            val policy = if (afterManualSubmission) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.APPEND
            val enqueued = enqueueConfirmed(accountKeyId, delay, policy, version)
            check(enqueued || wakeVersion(accountKeyId) != version) { "Migration scheduling is paused" }
        }
    }

    internal suspend fun reconcileScheduledWake(accountKeyId: String, version: Long = wakeVersion(accountKeyId)) {
        if (migrationResetPending(context)) return
        val manager = WorkManager.getInstance(context)
        val pending = manager.getWorkInfosForUniqueWork(workId(accountKeyId)).await()
            .earliestScheduledWake()
        if (pending != null) armFallback(accountKeyId, version) { pending.toWake() }
    }

    private suspend fun enqueueConfirmed(
        accountKeyId: String,
        delay: Duration,
        policy: ExistingWorkPolicy,
        expectedVersion: Long? = null,
        startsPlan: Boolean = false,
    ): Boolean {
        val manager by lazy { WorkManager.getInstance(context) }
        val request by lazy { newWorkRequest(accountKeyId, delay) }
        val (operation, version) = withContext(Dispatchers.IO) {
            MigrationAccountRetirement.keepWake(accountKeyId) {
                synchronized(wakeVersions) {
                    if (migrationResetPending(context)) return@synchronized null
                    val current = wakeVersion(accountKeyId)
                    if (expectedVersion != null && expectedVersion != current) return@synchronized null
                    if (startsPlan) {
                        MigrationCompletionAlerts.clear(context, accountKeyId)
                        completedPlans.remove(accountKeyId)
                    }
                    if (accountKeyId in completedPlans) return@synchronized null
                    val admitted =
                        if (policy == ExistingWorkPolicy.REPLACE) advanceWakeVersion(accountKeyId) else current
                    manager.enqueueUniqueWork(workId(accountKeyId), policy, request) to admitted
                }
            }
        } ?: return false
        operation.result.await()
        armFallback(accountKeyId, version) {
            if (policy == ExistingWorkPolicy.APPEND || policy == ExistingWorkPolicy.APPEND_OR_REPLACE) {
                Wake(request.id, 0, System.currentTimeMillis() + delay.inWholeMilliseconds)
            } else {
                val pending = manager.getWorkInfoById(request.id).await()
                if (pending == null && policy == ExistingWorkPolicy.KEEP) reconcileScheduledWake(accountKeyId, version)
                pending?.takeIf { it.state == WorkInfo.State.ENQUEUED && it.nextScheduleTimeMillis != Long.MAX_VALUE }
                    ?.let { Wake(request.id, it.runAttemptCount, it.nextScheduleTimeMillis) }
            }
        }
        return true
    }

    @Suppress("TooGenericExceptionCaught") // The wake is already durable. An alarm failure must not enqueue again.
    private suspend fun armFallback(accountKeyId: String, version: Long, resolve: suspend () -> Wake?) {
        if (migrationResetPending(context)) return
        try {
            val wake = resolve() ?: return
            MigrationAccountRetirement.keepWake(accountKeyId) {
                synchronized(wakeVersions) {
                    if (migrationResetPending(context)) return@synchronized
                    val stillPending = accountKeyId !in completedPlans && wakeVersion(accountKeyId) == version &&
                        !MigrationWorkerHeartbeat.hasStarted(context, accountKeyId, wake.request, wake.attempt)
                    if (stillPending) {
                        migrationLog("MigrationScheduler: arming the fallback for the next migration wake.")
                        MigrationWorkerHeartbeat.stampScheduled(
                            context, accountKeyId, wake.request, wake.attempt, wake.dueAt
                        )
                        val delay = (wake.dueAt - System.currentTimeMillis()).milliseconds + WORKER_LATE_MARGIN
                        migrationDueAlarmScheduler.schedule(accountKeyId, delay.coerceAtLeast(Duration.ZERO))
                        migrationDueAlarmScheduler.updateBootRegistration(enabled = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("MigrationScheduler: fallback alarm unavailable (${e.javaClass.simpleName}).")
        }
    }

    fun cancel(accountKeyId: String) {
        cancelWork(accountKeyId)
    }

    suspend fun cancelAndWait(accountKeyId: String) {
        cancelWork(accountKeyId).result.await()
    }

    suspend fun cancelWalletWorkAndWait() {
        val cancellation = synchronized(wakeVersions) {
            wakeVersions.clear()
            completedPlans.clear()
            walletWakeVersion.value = ++wakeClock
            WorkManager.getInstance(context).cancelAllWorkByTag(MigrationWorker::class.java.name)
        }
        cancellation.result.await()
    }

    private fun cancelWork(accountKeyId: String): Operation = synchronized(wakeVersions) {
        advanceWakeVersion(accountKeyId)
        completedPlans.remove(accountKeyId)
        migrationLog("MigrationScheduler: cancelling a migration work chain.")
        val operation = WorkManager.getInstance(context).cancelUniqueWork(workId(accountKeyId))
        migrationDueAlarmScheduler.cancel(accountKeyId)
        MigrationWorkerHeartbeat.clear(context, accountKeyId)
        refreshBootRegistration(context, migrationDueAlarmScheduler)
        operation
    }

    companion object {
        private val successorWrites = Mutex()
        private var wakeClock = 0L
        private val walletWakeVersion = MutableStateFlow(0L)
        internal val walletWakeVersions = walletWakeVersion.asStateFlow()

        internal fun walletWakeVersion(): Long = walletWakeVersion.value

        internal fun wakeVersion(accountKeyId: String): Long =
            synchronized(wakeVersions) { wakeVersions[accountKeyId] ?: walletWakeVersion.value }

        internal fun wakeVersion(accountKeyId: String, generation: Long): Long? =
            synchronized(wakeVersions) {
                if (walletWakeVersion.value == generation) wakeVersion(accountKeyId) else null
            }

        internal fun recordWorkerStart(
            context: Context,
            accountKeyId: String,
            requestId: UUID,
            attempt: Int,
            allowCompletionRecheck: Boolean = false,
        ): Long? = synchronized(wakeVersions) {
            when {
                migrationResetPending(context) -> null
                // Retain the version without writing a new wake. An active plan can reopen it.
                accountKeyId in completedPlans -> wakeVersion(accountKeyId).takeIf { allowCompletionRecheck }
                else -> {
                    MigrationWorkerHeartbeat.stampRun(context, accountKeyId, requestId, attempt)
                    refreshBootRegistration(context, MigrationDueAlarmScheduler(context))
                    advanceWakeVersion(accountKeyId)
                }
            }
        }

        internal suspend fun armRetry(
            context: Context,
            accountKeyId: String,
            requestId: UUID,
            startedAttempt: Int,
            version: Long,
        ) {
            // The WorkManager retry reuses this UUID and starts its configured default backoff
            // when doWork returns. The alarm's late margin absorbs that handoff interval.
            MigrationScheduler(context).armFallback(accountKeyId, version) {
                val multiplier = 1L shl startedAttempt.coerceIn(0, RETRY_BACKOFF_SHIFT_LIMIT)
                val backoff = WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS * multiplier
                val dueAt = System.currentTimeMillis() + backoff.coerceAtMost(WorkRequest.MAX_BACKOFF_MILLIS)
                Wake(requestId, startedAttempt + 1, dueAt)
            }
        }

        internal fun withdrawCompletedFallback(
            context: Context,
            accountKeyId: String,
            onCleared: (firstCompletion: Boolean) -> Unit,
        ) {
            MigrationAccountRetirement.admit(accountKeyId) {
                synchronized(wakeVersions) {
                    if (migrationResetPending(context)) return@synchronized
                    val firstCompletion = completedPlans.add(accountKeyId)
                    advanceWakeVersion(accountKeyId)
                    MigrationDueAlarmScheduler(context).cancel(accountKeyId)
                    MigrationWorkerHeartbeat.clear(context, accountKeyId)
                    refreshBootRegistration(context, MigrationDueAlarmScheduler(context))
                    onCleared(firstCompletion)
                }
            }
        }

        private fun advanceWakeVersion(accountKeyId: String): Long =
            (++wakeClock).also { wakeVersions[accountKeyId] = it }

        /**
         * How long past the expected worker run the fallback alarm waits before concluding the
         * worker is dead — absorbs ordinary WorkManager dispatch slack without false alarms.
         */
        val WORKER_LATE_MARGIN = 2.minutes

        private const val RETRY_BACKOFF_SHIFT_LIMIT = 20

        const val WORK_ID_PREFIX = "co.electriccoin.zcash.migration_transfer"
        const val KEY_ACCOUNT_KEY_ID = "co.electriccoin.zcash.migration.work_account_key_id"

        fun workId(accountKeyId: String): String = "${WORK_ID_PREFIX}_$accountKeyId"

        fun newWorkRequest(accountKeyId: String, delay: Duration, existingId: UUID? = null): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<MigrationWorker>()
                .apply { existingId?.let(::setId) }
                .setConstraints(workConstraints())
                .setInitialDelay(delay.toJavaDuration())
                .setInputData(workDataOf(KEY_ACCOUNT_KEY_ID to accountKeyId))
                .build()

        private fun workConstraints(): Constraints =
            if (BuildConfig.DEBUG) {
                Constraints.NONE
            } else {
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            }
    }
}

// A resumed WorkManager read cannot arm an alarm for a chain already replaced or cancelled.
private val wakeVersions = mutableMapOf<String, Long>()
private val completedPlans = mutableSetOf<String>()

internal fun hasMigrationCompletionFence(accountKeyId: String): Boolean =
    synchronized(wakeVersions) { accountKeyId in completedPlans }

internal fun rearmMigrationCompletion(context: Context, accountKeyId: String, canRead: () -> Boolean) {
    MigrationAccountRetirement.keepWake(accountKeyId) {
        synchronized(wakeVersions) {
            if (canRead() && !migrationResetPending(context)) {
                MigrationCompletionAlerts.clear(context, accountKeyId)
                completedPlans.remove(accountKeyId)
            }
        }
    }
}

internal fun restoreMigrationFallbackAfterBoot(
    context: Context,
    alarms: MigrationDueAlarmScheduler = MigrationDueAlarmScheduler(context),
    now: () -> Long = System::currentTimeMillis,
) {
    for (owner in MigrationWorkerHeartbeat.accountKeyIds(context)) {
        MigrationAccountRetirement.keepWake(owner) {
            synchronized(wakeVersions) {
                if (!migrationResetPending(context) && owner !in completedPlans) {
                    MigrationWorkerHeartbeat.pendingWakeAt(context, owner)?.let { due ->
                        val delay = (due - now()).milliseconds + MigrationScheduler.WORKER_LATE_MARGIN
                        alarms.schedule(owner, delay.coerceAtLeast(Duration.ZERO))
                    }
                }
            }
        }
    }
    synchronized(wakeVersions) {
        if (!migrationResetPending(context)) refreshBootRegistration(context, alarms)
    }
}

@Suppress("TooGenericExceptionCaught") // An optional boot reminder must not affect worker admission.
private fun refreshBootRegistration(context: Context, alarms: MigrationDueAlarmScheduler) {
    try {
        val pending = MigrationWorkerHeartbeat.accountKeyIds(context).any {
            MigrationWorkerHeartbeat.pendingWakeAt(context, it) != null
        }
        alarms.updateBootRegistration(pending)
    } catch (e: Exception) {
        migrationLog("Could not read migration fallback reminders (${e.javaClass.simpleName}).")
    }
}

private data class Wake(
    val request: UUID,
    val attempt: Int,
    val dueAt: Long,
)

private fun List<WorkInfo>.earliestScheduledWake() =
    filter { it.state == WorkInfo.State.ENQUEUED && it.nextScheduleTimeMillis != Long.MAX_VALUE }
        .minByOrNull { it.nextScheduleTimeMillis }

private fun WorkInfo.earlierDelay(wake: Wake, requested: Duration, afterManualSubmission: Boolean): Duration? {
    val lag = wake.dueAt - System.currentTimeMillis() - requested.inWholeMilliseconds
    if (!afterManualSubmission || runAttemptCount != 0 || lag <= 0L) return null
    return (initialDelayMillis - lag).coerceAtLeast(0L).milliseconds
}

private fun WorkInfo.toWake() = Wake(
    request = id,
    attempt = runAttemptCount,
    dueAt = if (state == WorkInfo.State.BLOCKED) {
        System.currentTimeMillis() + initialDelayMillis
    } else {
        nextScheduleTimeMillis
    },
)

private fun migrationResetPending(context: Context): Boolean =
    GlobalContext.getOrNull()?.getOrNull<ResetProgressStore>()?.isPending?.value == true ||
        ResetProgressStore.hasPendingMarker(context)
