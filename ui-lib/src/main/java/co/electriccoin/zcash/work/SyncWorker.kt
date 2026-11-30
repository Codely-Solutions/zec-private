package co.electriccoin.zcash.work

import android.content.Context
import androidx.annotation.Keep
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.migration.MigrationGate
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.stampWalletSync
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.until
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.time.Instant as ObservationTime
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.toDuration
import kotlin.time.toJavaDuration

// TODO [#1249]: Add documentation and tests on background syncing
// TODO [#1249]: https://github.com/Electric-Coin-Company/zashi-android/issues/1249
@Keep
class SyncWorker(
    context: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(context, workerParameters),
    KoinComponent {
    private val synchronizerProvider: SynchronizerProvider by inject()
    private val migrationGate: MigrationGate by inject()
    private val resetProgressStore: ResetProgressStore by inject()
    private val lastNetworkActivity: LastNetworkActivityStorageProvider by inject()
    private val transportGate: WalletSdkTransportGate by inject()
    private val transportAccess: WalletTransportAccess by inject()
    private val walletWriteAccess: WalletWriteAccess by inject()

    override suspend fun doWork(): Result {
        if (resetProgressStore.isPending.value || transportGate.inputSuspended || migrationGate.isMigrationActive()) {
            Twig.debug { "BG Sync: wallet input is paused; skipping" }
            return Result.success()
        }

        Twig.debug { "BG Sync: starting..." }

        val suspended = combine(resetProgressStore.isPending, transportGate.inputSuspension) { reset, transport ->
            reset || transport
        }
        val wallet = walletWriteAccess.token()
        val observed = awaitBackgroundSync(synchronizerProvider.synchronizer, suspended)

        Twig.debug { "BG Sync: terminating..." }

        if (observed != null) {
            lastNetworkActivity.stampWalletSync(walletWriteAccess, wallet, observed.time) {
                synchronizerProvider.isCurrentEngine(observed.engine) && !transportAccess.isRetired(observed.engine) &&
                    !resetProgressStore.isPending.value
            }
        }
        return Result.success()
    }

    companion object {
        private val SYNC_PERIOD = 24.hours
        private val SYNC_DAY_SHIFT = 1.days // Move to tomorrow
        private val SYNC_START_TIME_HOURS = 3.hours // Start around 3 a.m. at night
        private val SYNC_START_TIME_MINUTES = 60.minutes // Randomize with minutes until 4 a.m.

        fun newWorkRequest(): PeriodicWorkRequest {
            val targetTimeDiff = calculateTargetTimeDifference()

            Twig.debug { "BG Sync: necessary trigger delay time: $targetTimeDiff" }

            val constraints =
                Constraints
                    .Builder()
                    .setRequiresStorageNotLow(true)
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresCharging(true)
                    .build()

            // TODO [#1258]: Consider using flexInterval in BG sync trigger planning
            // TODO [#1258]: https://github.com/Electric-Coin-Company/zashi-android/issues/1258
            return PeriodicWorkRequestBuilder<SyncWorker>(SYNC_PERIOD.toJavaDuration())
                .setConstraints(constraints)
                .setInitialDelay(targetTimeDiff.toJavaDuration())
                .build()
        }

        private fun calculateTargetTimeDifference(): Duration {
            val currentTimeZone: TimeZone = TimeZone.currentSystemDefault()

            val now: Instant = Clock.System.now()

            val targetTime =
                now
                    .plus(SYNC_DAY_SHIFT)
                    .toLocalDateTime(currentTimeZone)
                    .date
                    .atTime(
                        hour = SYNC_START_TIME_HOURS.inWholeHours.toInt(),
                        // Even though the WorkManager will trigger the work approximately at the set time, it's
                        // better to randomize time in 3-4 a.m. This generates a number between 0 (inclusive) and 60
                        // (exclusive)
                        minute = Random.nextInt(0, SYNC_START_TIME_MINUTES.inWholeMinutes.toInt())
                    )

            Twig.debug { "BG Sync: calculated target time: ${targetTime.time}" }

            return now
                .until(
                    other = targetTime.toInstant(currentTimeZone),
                    unit = DateTimeUnit.MILLISECOND,
                    timeZone = currentTimeZone
                ).toDuration(DurationUnit.MILLISECONDS)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitBackgroundSync(
    synchronizers: Flow<Synchronizer?>,
    suspended: Flow<Boolean>,
): BackgroundSyncCompletion? =
    suspended.distinctUntilChanged().flatMapLatest { interrupted ->
        if (interrupted) {
            flowOf(null)
        } else {
            synchronizers.flatMapLatest { synchronizer ->
                synchronizer?.observeBackgroundSyncAttempt() ?: emptyFlow()
            }
        }
    }.first()

internal data class BackgroundSyncCompletion(val engine: Synchronizer, val time: ObservationTime)

private fun Synchronizer.observeBackgroundSyncAttempt(): Flow<BackgroundSyncCompletion?> = flow {
    var sawWork = false
    status.collect {
        when (it) {
            Synchronizer.Status.INITIALIZING, Synchronizer.Status.SYNCING -> sawWork = true
            Synchronizer.Status.DISCONNECTED, Synchronizer.Status.SYNCED -> {
                val observed = if (sawWork) {
                    BackgroundSyncCompletion(this@observeBackgroundSyncAttempt, ObservationTime.now())
                } else {
                    null
                }
                emit(observed)
            }
            else -> Unit
        }
    }
}
