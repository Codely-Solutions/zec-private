package co.electriccoin.zcash.work

import android.content.Context
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.core.content.edit
import java.util.UUID

/**
 * Two plain-SharedPreferences timestamps forming the worker's dead-man's switch (design with
 * the product owner, 2026-07-30 late evening): [stampScheduled] records when the NEXT worker run is
 * expected and which WorkManager request should run. [stampRun] records that actual worker
 * entry. [MigrationTransferDueReceiver]'s alarm fires a late-margin after the expected
 * time and compares the two — a worker that ran clears the check; one the OS silently killed or
 * deferred (Doze, OEM killers, background restrictions) trips it and raises the fallback
 * "step due" notification whose tap re-kicks the worker through the app.
 *
 * OS-plumbing telemetry only — nothing about the migration plan is persisted here (that stays
 * engine-owned); plain prefs (not encrypted) on purpose: two wall-clock instants, no secrets.
 */
object MigrationWorkerHeartbeat {
    /** Accounts with app-owned fallback state, including accounts unavailable from the SDK during reset. */
    fun accountKeyIds(context: Context): Set<String> =
        prefs(context).all.keys.mapNotNull { key ->
            when {
                key.startsWith(KEY_NEXT_WAKE) -> key.removePrefix(KEY_NEXT_WAKE)
                key.startsWith(KEY_LAST_RUN) -> key.removePrefix(KEY_LAST_RUN)
                key.startsWith(KEY_REMOVAL_PENDING) -> key.removePrefix(KEY_REMOVAL_PENDING)
                else -> MigrationCompletionAlerts.accountKeyFor(key)
            }?.takeIf { it.isNotEmpty() }
        }.toSet()

    fun stampScheduled(context: Context, accountKeyId: String, request: UUID, attempt: Int, dueAtEpochMillis: Long) {
        prefs(context).edit {
            putLong(KEY_NEXT_WAKE + accountKeyId, dueAtEpochMillis)
            putString(KEY_NEXT_REQUEST + accountKeyId, requestIdentity(request, attempt))
        }
    }

    fun stampRun(context: Context, accountKeyId: String, request: UUID, attempt: Int) {
        prefs(context).edit {
            putLong(KEY_LAST_RUN + accountKeyId, System.currentTimeMillis())
            putString(KEY_LAST_REQUEST + accountKeyId, requestIdentity(request, attempt))
        }
    }

    internal fun hasStarted(context: Context, accountKeyId: String, request: UUID, attempt: Int): Boolean =
        prefs(context).getString(KEY_LAST_REQUEST + accountKeyId, null)
            .coversWorkerAttempt(requestIdentity(request, attempt))

    internal fun isWakeLate(context: Context, accountKeyId: String, now: Long): Boolean {
        val storage = prefs(context)
        return migrationWorkerIsLate(
            now = now,
            expectedRunAt = storage.getLong(KEY_NEXT_WAKE + accountKeyId, -1L).takeIf { it >= 0 },
            lastRunAt = storage.getLong(KEY_LAST_RUN + accountKeyId, -1L).takeIf { it >= 0 },
            expectedRequest = storage.getString(KEY_NEXT_REQUEST + accountKeyId, null),
            startedRequest = storage.getString(KEY_LAST_REQUEST + accountKeyId, null),
        )
    }

    internal fun pendingWakeAt(context: Context, accountKeyId: String): Long? {
        val storage = prefs(context)
        val expected = storage.getLong(KEY_NEXT_WAKE + accountKeyId, -1L).takeIf { it >= 0 } ?: return null
        return expected.takeUnless {
            workerStartedForWake(
                expectedRunAt = expected,
                lastRunAt = storage.getLong(KEY_LAST_RUN + accountKeyId, -1L).takeIf { it >= 0 },
                expectedRequest = storage.getString(KEY_NEXT_REQUEST + accountKeyId, null),
                startedRequest = storage.getString(KEY_LAST_REQUEST + accountKeyId, null),
            )
        }
    }

    internal fun removalPending(context: Context, accountKeyId: String): Boolean =
        prefs(context).getBoolean(KEY_REMOVAL_PENDING + accountKeyId, false)

    /** Record before native deletion; a restarted process must resolve ownership before notifying. */
    internal fun recordRemovalPending(context: Context, accountKeyId: String): Boolean =
        prefs(context).edit().putBoolean(KEY_REMOVAL_PENDING + accountKeyId, true).commit()

    internal fun clearRemovalPending(context: Context, accountKeyId: String) {
        if (removalPending(context, accountKeyId)) {
            prefs(context).edit().remove(KEY_REMOVAL_PENDING + accountKeyId).commit()
        }
    }

    fun clear(context: Context, accountKeyId: String) {
        prefs(context).edit {
            remove(KEY_NEXT_WAKE + accountKeyId)
            remove(KEY_LAST_RUN + accountKeyId)
            remove(KEY_NEXT_REQUEST + accountKeyId)
            remove(KEY_LAST_REQUEST + accountKeyId)
        }
    }

    private const val KEY_NEXT_WAKE = "next_wake_at_"
    private const val KEY_LAST_RUN = "last_run_at_"
    private const val KEY_NEXT_REQUEST = "next_wake_request_"
    private const val KEY_LAST_REQUEST = "last_run_request_"
    private const val KEY_REMOVAL_PENDING = "removal_pending_"
}

/** A confirmed completion alert survives the Android process that posted it. */
internal object MigrationCompletionAlerts {
    fun post(context: Context, accountKeyId: String, notifier: MigrationNotifier) {
        if (wasPosted(context, accountKeyId) || !notifier.notifyMigrationComplete(accountKeyId)) return
        if (!prefs(context).edit().putBoolean(KEY_POSTED + accountKeyId, true).commit()) {
            migrationLog("Migration completion alert could not be recorded.")
        }
    }

    @Suppress("TooGenericExceptionCaught") // An alert failure cannot stop migration.
    suspend fun rearmIfActive(
        context: Context,
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        canRead: () -> Boolean,
        requireFenceCheck: Boolean = false,
    ) {
        try {
            if (!canRead() || !needsRearm(context, accountKeyId)) return
            if (!canRead() || sdk.getMigrationStateUnreconciled() !is MigrationState.InProgress) return
            withContext(Dispatchers.IO) { rearmMigrationCompletion(context, accountKeyId, canRead) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requireFenceCheck && hasMigrationCompletionFence(accountKeyId)) throw e
            migrationLog("Migration completion alert rearm unavailable (${e.javaClass.simpleName}).")
        }
    }

    suspend fun beforeDecision(
        context: Context,
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        canRead: () -> Boolean,
    ) = rearmIfActive(context, sdk, accountKeyId, canRead, requireFenceCheck = true)

    suspend fun prepareRecoveryWake(
        context: Context,
        sdk: OrchardMigrationSdk,
        accountKeyId: String,
        isCurrent: () -> Boolean,
    ): Boolean {
        if (!hasMigrationCompletionFence(accountKeyId)) return isCurrent()
        return MigrationDriveOnce.tryDrive {
            rearmIfActive(context, sdk, accountKeyId, isCurrent)
            isCurrent() && !hasMigrationCompletionFence(accountKeyId)
        } == true
    }

    private fun needsRearm(context: Context, accountKeyId: String): Boolean =
        hasMigrationCompletionFence(accountKeyId) || wasPosted(context, accountKeyId)

    private fun wasPosted(context: Context, accountKeyId: String): Boolean =
        prefs(context).getBoolean(KEY_POSTED + accountKeyId, false)

    fun clear(context: Context, accountKeyId: String) {
        val storage = prefs(context)
        val key = KEY_POSTED + accountKeyId
        if (storage.getBoolean(key, false)) storage.edit().remove(key).commit()
    }

    fun accountKeyFor(key: String): String? = key.takeIf { it.startsWith(KEY_POSTED) }?.removePrefix(KEY_POSTED)

    private const val KEY_POSTED = "completion_alert_posted_"
}

private fun prefs(context: Context) =
    context.getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE)

private fun requestIdentity(request: UUID, attempt: Int) = "$request:$attempt"

internal fun String?.coversWorkerAttempt(expected: String): Boolean {
    if (this == null || substringBefore(':') != expected.substringBefore(':')) return false
    val startedAttempt = substringAfter(':', "").toIntOrNull()
    val expectedAttempt = expected.substringAfter(':', "").toIntOrNull()
    return if (startedAttempt != null && expectedAttempt != null) {
        startedAttempt >= expectedAttempt
    } else {
        this == expected
    }
}
