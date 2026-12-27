package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coVerify
import io.mockk.every
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.assertFailsWith
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationCompletionNotificationTest {
    @Test
    fun removalDrainsDailySyncButNeverInterruptsAMigration() = runTest {
        fun driver() = MigrationDriveOnce(
            RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk()
        )
        val worker = driver()
        val removal = driver()
        val running = CompletableDeferred<Unit>()
        var drained = false
        val caller = launch {
            worker.runDailySync {
                running.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        delay(50)
                        drained = true
                    }
                }
            }
        }
        running.await()
        assertEquals(true, removal.withExclusiveAccess { drained })
        caller.join()
        assertFalse(caller.isCancelled)
        worker.withIdleDrive {
            assertNull(removal.withExclusiveAccess<Boolean> { error("must defer") })
            removal.runDailySync { error("cannot overlap migration") }
        }
    }

    @Test
    fun interruptedSyncAndFailedProofKeepTheWalletQuietGap() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(mockk<MigrationAdvanceStep.Prove>(), next = null)
            every { isSyncBlocked() } returns MutableStateFlow(false)
            coEvery { finalizeReadyTransfers() } throws java.io.IOException()
        }
        val started = CompletableDeferred<Unit>()
        val engine = mockk<Synchronizer> {
            coEvery { syncToTip(SYNC_TIMEOUT) } coAnswers {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val provider = mockk<SynchronizerProvider> { coEvery { getSynchronizerOrNull() } returns engine }
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxUnitFun = true)
        val drive = MigrationDriveOnce(
            RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), provider, activity, mockk(), mockk()
        )

        val job = launch { drive.run(sdk, "cancelled") }
        started.await()
        job.cancel()
        job.join()
        coVerify(exactly = 1) { activity.stampNow() }
        coVerify(exactly = 0) { sdk.finalizeReadyTransfers() }

        coEvery { engine.syncToTip(SYNC_TIMEOUT) } returns Synchronizer.SyncBurstResult.entries.first {
            it != Synchronizer.SyncBurstResult.UNAVAILABLE && it != Synchronizer.SyncBurstResult.PRIVACY_BLOCKED
        }
        assertFailsWith<java.io.IOException> { drive.run(sdk, "failed") }
        coVerify(exactly = 2) { activity.stampNow() }
        coVerify(exactly = 1) { sdk.finalizeReadyTransfers() }
    }

    @Test
    fun delayedRecoveryCannotReplaceANewerScheduledWake() {
        val context = RuntimeEnvironment.getApplication()
        val key = "rearmed"
        MigrationWorkerHeartbeat.stampScheduled(context, key, 1L, "old")
        val recover = MigrationScheduler(context).recoveryFor(key)
        MigrationWorkerHeartbeat.stampScheduled(context, key, 2L, "new")
        recover()
        assertEquals("new", MigrationWorkerHeartbeat.wakeId(context, key))
        assertEquals(2L, MigrationWorkerHeartbeat.nextWakeAt(context, key))
    }

    @Test
    fun onlyConfirmedSettlementConsumesTheMatchingWakeOnce() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val sdk = mockk<OrchardMigrationSdk>()
        val drive = MigrationDriveOnce(context, notifier, mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
        val key = "migration-test"
        MigrationWorkerHeartbeat.stampScheduled(context, key, 1L, "initial")
        coEvery { sdk.nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Complete, next = null)
        coEvery { sdk.getMigrationState() } returns MigrationState.ReadyToPropose
        drive.run(sdk, key)
        verify(exactly = 0) { notifier.notifyMigrationComplete(any()) }

        coEvery { sdk.getMigrationState() } coAnswers {
            MigrationWorkerHeartbeat.stampScheduled(context, key, 2L, "replacement")
            MigrationState.Complete
        }
        drive.run(sdk, key)
        assertEquals("replacement", MigrationWorkerHeartbeat.wakeId(context, key))
        verify(exactly = 0) { notifier.notifyMigrationComplete(any()) }

        coEvery { sdk.getMigrationState() } returns MigrationState.Complete
        val wallet = assertNotNull(MigrationScheduler.captureWalletWake(context))
        val before = assertNotNull(MigrationScheduler.captureAccountWake(context, key, wallet))
        val recover = MigrationScheduler(context).recoveryFor(key)
        drive.run(sdk, key)
        assertFalse(MigrationScheduler.whileWalletWorkAvailable(context, before) { error("Late retry") })
        recover()
        assertNull(MigrationWorkerHeartbeat.wakeId(context, key))
        drive.run(sdk, key)
        verify(exactly = 1) { notifier.notifyMigrationComplete(key) }
        verify(exactly = 1) { notifier.cancelStepDue(key) }
        assertNull(MigrationWorkerHeartbeat.nextWakeAt(context, key))
    }
}
