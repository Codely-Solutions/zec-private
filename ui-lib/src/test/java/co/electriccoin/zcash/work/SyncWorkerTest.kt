package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.migration.MigrationGate
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class SyncWorkerTest {
    private val engine = mockk<Synchronizer>()
    private val engines = MutableStateFlow<Synchronizer?>(engine)
    private val provider = mockk<SynchronizerProvider> {
        every { synchronizer } returns engines
        every { isCurrentSynchronizer(engine) } answers { engines.value === engine }
    }
    private val gate = mockk<MigrationGate> {
        coEvery { runDailySyncIfIdle(any()) } coAnswers { firstArg<suspend () -> Unit>()() }
    }
    private val access = WalletWriteAccess()
    private val activity = mockk<LastNetworkActivityStorageProvider>(relaxUnitFun = true)

    private suspend fun sync(enabled: suspend () -> Boolean = { true }) =
        SyncWorker.advanceDailySync(provider, gate, access, activity, enabled)

    @Test
    fun drivesFreshPassAndStampsOnlyPossibleNetworkAttempts() = runTest {
        for (result in Synchronizer.SyncBurstResult.entries) {
            coEvery { engine.syncToTip(3.minutes) } returns result
            sync()
        }
        coVerify(exactly = Synchronizer.SyncBurstResult.entries.size) { engine.syncToTip(3.minutes) }
        coVerify(exactly = 4) { activity.stampNow() }
    }

    @Test
    fun missingEnginePreferenceChangeAndResetPreventSync() = runTest {
        engines.value = null
        sync()
        engines.value = engine
        var enabled = true
        sync { enabled.also { enabled = false } }
        access.beginReset()
        sync()
        coVerify(exactly = 0) { engine.syncToTip(any()) }
        coVerify(exactly = 0) { activity.stampNow() }
    }

    @Test
    fun resetDrainsBurstBeforeEngineRetiresWithoutWritingNewWalletPreferences() = runTest {
        val started = CompletableDeferred<Unit>()
        coEvery { engine.syncToTip(any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }
        val work = launch { sync() }
        started.await()
        access.beginReset()
        kotlinx.coroutines.withTimeout(5.seconds) { work.join() }
        coVerify(exactly = 0) { activity.stampNow() }
    }

    @Test
    fun retiringEngineCancelsBurstWithoutFollowingReplacement() = runTest {
        val started = CompletableDeferred<Unit>()
        coEvery { engine.syncToTip(any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }
        val work = launch { sync() }
        started.await()
        val other = mockk<Synchronizer>()
        engines.value = other
        work.join()
        coVerify(exactly = 0) { other.syncToTip(any()) }
        coVerify(exactly = 1) { activity.stampNow() }
    }

    @Test
    fun firstSyncTargetsTheNextLocalDateAcrossBothClockChanges() {
        val zone = TimeZone.of("Europe/Paris")
        fun checkTarget(start: String, expected: String) {
            val now = Instant.parse(start)
            val delay = SyncWorker.calculateTargetTimeDifference(now, zone, minute = 15)
            assertEquals(Instant.parse(expected), now + delay)
        }

        // Spring Saturday 23:30 CET precedes the short Sunday.
        checkTarget("2026-03-28T22:30:00Z", "2026-03-29T01:15:00Z")
        // Autumn Sunday 00:30 CEST precedes the repeated hour.
        checkTarget("2026-10-24T22:30:00Z", "2026-10-26T02:15:00Z")
        checkTarget("2026-12-27T00:30:00Z", "2026-12-28T02:15:00Z")
    }
}
