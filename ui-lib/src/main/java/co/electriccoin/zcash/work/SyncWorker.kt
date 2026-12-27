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
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.migration.MigrationGate
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.plus
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.toJavaDuration

@Keep
class SyncWorker(
    context: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(context, workerParameters),
    KoinComponent {
    private val synchronizerProvider: SynchronizerProvider by inject()
    private val migrationGate: MigrationGate by inject()
    private val lastNetworkActivity: LastNetworkActivityStorageProvider by inject()

    private val access: WalletWriteAccess by inject()
    private val preferences: StandardPreferenceProvider by inject()

    override suspend fun doWork(): Result {
        advanceDailySync(synchronizerProvider, migrationGate, access, lastNetworkActivity) {
            StandardPreferenceKeys.IS_BACKGROUND_SYNC_ENABLED.getValue(preferences())
        }
        return Result.success()
    }

    companion object {
        // After onBackground(), status can still say SYNCED for yesterday's tip.
        @OptIn(ExperimentalCoroutinesApi::class)
        internal suspend fun advanceDailySync(
            provider: SynchronizerProvider,
            gate: MigrationGate,
            access: WalletWriteAccess,
            activity: LastNetworkActivityStorageProvider,
            enabled: suspend () -> Boolean,
        ) {
            val owner = access.token()
            if (!access.permits(owner) || !enabled()) return
            val engines = provider.synchronizer
            val engine = withTimeoutOrNull(30.seconds) { engines.filterNotNull().first() } ?: return
            engines.combine(access.admissionChanges) { current, _ -> current }
                .mapLatest { current ->
                    if (current !== engine || !access.permits(owner)) return@mapLatest
                    gate.runDailySyncIfIdle {
                        if (enabled() && access.permits(owner) && provider.isCurrentSynchronizer(engine)) {
                            syncCurrentEngine(engine, access, owner, activity)
                        }
                    }
                }.first()
        }

        private suspend fun syncCurrentEngine(
            engine: Synchronizer,
            access: WalletWriteAccess,
            owner: Long,
            activity: LastNetworkActivityStorageProvider,
        ) {
            var attempted = true
            try {
                val result = engine.syncToTip(timeout = 3.minutes)
                attempted = result != Synchronizer.SyncBurstResult.PRIVACY_BLOCKED &&
                    result != Synchronizer.SyncBurstResult.UNAVAILABLE
            } finally {
                // Even a cancelled burst may have reached the server. Preserve the migration quiet gap.
                if (attempted) {
                    withContext(NonCancellable) { access.write(owner) { activity.stampNow() } }
                }
            }
        }

        private val SYNC_PERIOD = 24.hours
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

        // A local calendar day can span 23 or 25 hours. Only the initial run targets tomorrow.
        internal fun calculateTargetTimeDifference(
            now: Instant = Clock.System.now(),
            zone: TimeZone = TimeZone.currentSystemDefault(),
            minute: Int = Random.nextInt(SYNC_START_TIME_MINUTES.inWholeMinutes.toInt()),
        ): Duration {
            val tomorrow = now.toLocalDateTime(zone).date.plus(1, DateTimeUnit.DAY)
            val target = tomorrow.atTime(SYNC_START_TIME_HOURS.inWholeHours.toInt(), minute)
            return target.toInstant(zone) - now
        }
    }
}
