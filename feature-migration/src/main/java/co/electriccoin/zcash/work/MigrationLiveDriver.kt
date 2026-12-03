package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.readUnreconciledLiveReadout
import co.electriccoin.zcash.ui.common.usecase.MigrationSdkLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The app-scoped fast path: while the process is alive, this drives the migration forward far
 * more precisely than WorkManager alone (no Doze/OEM-scheduler batching) — by calling the EXACT
 * SAME [MigrationDriveOnce.run] the WorkManager worker calls, so there is one decision path,
 * never two. [startIfNotRunning] is safe to call from every trigger point that knows a migration
 * might be active (post-commit, app-open) — it is a no-op if a loop for that account is already
 * running. The worker chain remains the durable background path (survives process death); this
 * driver adds nothing to correctness, only speed, while the app is alive.
 */
interface MigrationLiveDriver {
    fun startIfNotRunning(accountKeyId: String)

    /** Cancel the account loop and drain its last read before clearing account state. */
    suspend fun stopAndJoin(accountKeyId: String)

    /** Cancel and drain process-owned work before wallet erasure. */
    suspend fun stopAll()
}

class MigrationLiveDriverImpl(
    private val migrationDriveOnce: MigrationDriveOnce,
    private val lookupSdk: suspend (String) -> MigrationSdkLookup,
    private val migrationTransferStateRepository: MigrationTransferStateRepository,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    private val resetPending: () -> Boolean = { false },
) : MigrationLiveDriver {
    private val runningJobs = ConcurrentHashMap<String, Job>()

    @Synchronized
    override fun startIfNotRunning(accountKeyId: String) {
        if (resetPending() || MigrationAccountRetirement.blocks(accountKeyId) ||
            runningJobs[accountKeyId]?.isCompleted == false
        ) return
        val candidate = scope.launch(start = CoroutineStart.LAZY) { loop(accountKeyId) }
        runningJobs[accountKeyId] = candidate
        candidate.invokeOnCompletion { runningJobs.remove(accountKeyId, candidate) }
        candidate.start()
    }

    override suspend fun stopAndJoin(accountKeyId: String) {
        runningJobs[accountKeyId]?.let {
            it.cancel()
            it.join()
        }
    }

    override suspend fun stopAll() {
        val jobs = synchronized(this) { runningJobs.values.toList() }
        jobs.forEach { it.cancel() }
        jobs.joinAll()
    }

    private suspend fun loop(accountKeyId: String) {
        migrationLog("MigrationLiveDriver: starting a migration loop.")
        refreshIfReady(accountKeyId)

        while (true) {
            try {
                val continueDriving = when (val lookup = lookupSdk(accountKeyId)) {
                    is MigrationSdkLookup.Ready -> advance(lookup.sdk, accountKeyId)
                    MigrationSdkLookup.NotReady -> {
                        delay(MIN_REARM_SECONDS.seconds)
                        true
                    }
                    MigrationSdkLookup.Gone, MigrationSdkLookup.RemovalManaged -> false
                }
                if (!continueDriving) {
                    migrationLog("MigrationLiveDriver: no admitted work. Stopping the loop.")
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A failed step or SDK read leaves the durable work intact for the next iteration.
                migrationLog("MigrationLiveDriver: step failed (${e.javaClass.simpleName}). Retrying.")
                delay(MIN_REARM_SECONDS.seconds)
            }
        }
    }

    private suspend fun advance(sdk: OrchardMigrationSdk, accountKeyId: String): Boolean {
        val result = migrationDriveOnce.run(sdk, accountKeyId)
        if (result !is DriveOnceResult.LockBusy && result != DriveOnceResult.RemovalManaged) {
            publishFreshReadout(sdk, accountKeyId)
        }
        return when (result) {
            is DriveOnceResult.NextWake -> {
                val effectiveDelay = if (result.respectAntiSpinFloor) {
                    maxOf(result.delay, MIN_REARM_SECONDS.seconds)
                } else {
                    result.delay
                }
                delayWithPeriodicRefresh(effectiveDelay, accountKeyId)
                true
            }
            is DriveOnceResult.LockBusy -> {
                delay(result.retryDelay)
                true
            }
            DriveOnceResult.RemovalManaged, DriveOnceResult.Terminal -> false
        }
    }

    /** Reacquire the admitted SDK before reading, including during a long scheduled wait. */
    private suspend fun refreshIfReady(accountKeyId: String) {
        runCatching {
            val lookup = lookupSdk(accountKeyId)
            if (lookup is MigrationSdkLookup.Ready) publishFreshReadout(lookup.sdk, accountKeyId)
        }.onFailure {
            if (it is CancellationException) throw it
        }
    }

    /**
     * Sleeps out [total], but for a wait long enough to matter (a re-armed gap can legitimately be
     * hours — the next transfer's own schedule, not a bug), wakes every [STALENESS_REFRESH_INTERVAL]
     * to republish a fresh readout. The driver is genuinely idle for the whole span (this call IS the
     * sleep — no step is running concurrently with it), so this refresh never contends with the
     * driver's own work; it only ever races an unrelated caller (worker/another live-driver start),
     * exactly like the loop's own per-step publish already does. Bounds Progress-screen (and any
     * other consumer's) staleness to roughly this interval instead of "however long until the next
     * actual step" (2026-08-06 Fable review: previously unbounded, and re-opening the screen didn't
     * help once the repository held a non-null value).
     */
    private suspend fun delayWithPeriodicRefresh(total: Duration, accountKeyId: String) {
        var remaining = total
        while (remaining > STALENESS_REFRESH_INTERVAL) {
            delay(STALENESS_REFRESH_INTERVAL)
            remaining -= STALENESS_REFRESH_INTERVAL
            refreshIfReady(accountKeyId)
        }
        delay(remaining)
    }

    /** Display reads stay outside the drive guard and preserve the last readout on transient failure. */
    private suspend fun publishFreshReadout(sdk: OrchardMigrationSdk, accountKeyId: String) {
        val generation = migrationTransferStateRepository.beginRefresh(accountKeyId)
        runCatching { sdk.readUnreconciledLiveReadout() }
            .onSuccess { migrationTransferStateRepository.publish(accountKeyId, generation, it) }
            .onFailure { if (it is CancellationException) throw it }
    }
}

/**
 * How stale a published [MigrationLiveReadout] is allowed to get during a long re-armed wait
 * before [MigrationLiveDriverImpl.delayWithPeriodicRefresh] wakes to republish. The refresh read is
 * on the SDK's no-mutex pure-read lane and runs only while the driver is otherwise idle (mid-sleep,
 * not mid-step), so — unlike the independent screen poll this repository replaced — it never
 * contends with the driver's own work.
 */
private val STALENESS_REFRESH_INTERVAL = 60.seconds
