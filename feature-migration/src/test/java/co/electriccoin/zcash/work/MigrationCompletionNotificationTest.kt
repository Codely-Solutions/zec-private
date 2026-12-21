package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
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
