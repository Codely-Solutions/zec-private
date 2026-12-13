package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationProgress
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationSdkLookup
import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import com.google.common.util.concurrent.Futures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationCompletionNotificationTest {
    @Test
    fun aDelayedWorkerRetriesABlockedAlertAndKeepsThePostedAlertAcrossRestart() = runTest {
        val fixture = Fixture()
        try {
            fixture.complete()
            assertTrue(forgetProcessCompletion(fixture.owner))

            assertEquals(Result.success(), fixture.worker.doWork())
            verify(exactly = 2) { fixture.notifier.notifyMigrationComplete(fixture.owner) }
            assertTrue(forgetProcessCompletion(fixture.owner))

            assertEquals(Result.success(), fixture.worker.doWork())
            verify(exactly = 2) { fixture.notifier.notifyMigrationComplete(fixture.owner) }
        } finally {
            forgetProcessCompletion(fixture.owner)
            stopKoin()
        }
    }

    @Test
    fun anActiveReplacementAfterABlockedAlertRetainsItsSuccessorAndCanNotify() = runTest {
        val fixture = Fixture()
        val manager = successorManager(fixture.owner)
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(fixture.context) } returns manager
            fixture.complete()
            assertTrue(hasMigrationCompletionFence(fixture.owner))
            fixture.observeWaitingReplacement()

            assertEquals(Result.success(), fixture.worker.doWork())
            assertFalse(hasMigrationCompletionFence(fixture.owner))
            verify(exactly = 1) {
                manager.enqueueUniqueWork(
                    MigrationScheduler.workId(fixture.owner), ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>(),
                )
            }
            assertTrue(MigrationWorkerHeartbeat.pendingWakeAt(fixture.context, fixture.owner) != null)

            fixture.complete()
            verify(exactly = 2) { fixture.notifier.notifyMigrationComplete(fixture.owner) }
        } finally {
            unmockkObject(WorkManager.Companion)
            forgetProcessCompletion(fixture.owner)
            stopKoin()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aBusyDriveKeepsTheFencedWorkerAliveUntilItCanObserveTheReplacement() = runTest {
        val fixture = Fixture()
        val manager = successorManager(fixture.owner)
        val releaseDrive = CompletableDeferred<Unit>()
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(fixture.context) } returns manager
            fixture.complete()
            fixture.observeWaitingReplacement()
            val holding = launch { MigrationDriveOnce.tryDrive { releaseDrive.await() } }
            runCurrent()
            try {
                assertBlockedReplacementRetries(fixture, manager)
                coVerify(exactly = 0) { fixture.sdk.getMigrationStateUnreconciled() }
            } finally {
                releaseDrive.complete(Unit)
                holding.join()
            }

            assertReplacementRetainsWake(fixture, manager)
        } finally {
            unmockkObject(WorkManager.Companion)
            forgetProcessCompletion(fixture.owner)
            stopKoin()
        }
    }

    @Test
    fun aFailedFencedStateReadRetriesBeforeDrivingTheReplacement() = runTest {
        val fixture = Fixture()
        val manager = successorManager(fixture.owner)
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(fixture.context) } returns manager
            fixture.complete()
            fixture.observeWaitingReplacement()
            coEvery { fixture.sdk.getMigrationStateUnreconciled() } throws IOException("Unavailable migration state")

            assertBlockedReplacementRetries(fixture, manager)
            coVerify(exactly = 1) { fixture.sdk.nextStep() }

            fixture.observeWaitingReplacement()
            assertReplacementRetainsWake(fixture, manager)
        } finally {
            unmockkObject(WorkManager.Companion)
            forgetProcessCompletion(fixture.owner)
            stopKoin()
        }
    }

    private suspend fun assertBlockedReplacementRetries(fixture: Fixture, manager: WorkManager) {
        assertEquals(Result.retry(), fixture.worker.doWork())
        assertTrue(hasMigrationCompletionFence(fixture.owner))
        verify(exactly = 1) { fixture.notifier.notifyMigrationComplete(fixture.owner) }
        verify(exactly = 0) { manager.enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>()) }
        assertNull(MigrationWorkerHeartbeat.pendingWakeAt(fixture.context, fixture.owner))
    }

    private suspend fun assertReplacementRetainsWake(fixture: Fixture, manager: WorkManager) {
        assertEquals(Result.success(), fixture.worker.doWork())
        assertFalse(hasMigrationCompletionFence(fixture.owner))
        verify(exactly = 1) {
            manager.enqueueUniqueWork(
                MigrationScheduler.workId(fixture.owner), ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>(),
            )
        }
        assertTrue(MigrationWorkerHeartbeat.pendingWakeAt(fixture.context, fixture.owner) != null)
    }

    private fun successorManager(owner: String): WorkManager {
        val workId = MigrationScheduler.workId(owner)
        return mockk {
            every { getWorkInfosForUniqueWork(workId) } returns Futures.immediateFuture(emptyList<WorkInfo>())
            every { enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>()) } returns mockk {
                every { result } returns Futures.immediateFuture(Operation.SUCCESS)
            }
        }
    }

    private class Fixture {
        val context: Context = RuntimeEnvironment.getApplication()
        val owner = "cf5631157de4479a809f432879c0b6a1"
        private val request = UUID.fromString("1f417b6e-2254-4aab-9ef7-b35ce912010a")
        val notifier = mockk<MigrationNotifier>(relaxed = true) {
            every { notifyMigrationComplete(owner) } returnsMany listOf(false, true)
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationState() } returns MigrationState.Complete
            coEvery { getMigrationTransferStates() } returns null
        }
        private val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        private val drive = MigrationDriveOnce(
            applicationContext = context,
            migrationNotifier = notifier,
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
            lastNetworkActivity = mockk(),
            migrationUpgradeNotice = mockk(),
            resetProgress = reset,
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )
        private val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns request
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
        }
        val worker = MigrationWorker(context, parameters)

        init {
            MigrationWorkerHeartbeat.stampScheduled(context, owner, request, 0, System.currentTimeMillis())
            startKoin {
                modules(module {
                    single { notifier }
                    single { reset }
                    single { drive }
                    single {
                        mockk<GetOrchardMigrationSdkUseCase> {
                            coEvery { lookup(owner) } returns MigrationSdkLookup.Ready(sdk)
                        }
                    }
                })
            }
        }

        suspend fun complete() {
            coEvery { sdk.nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Complete, null)
            coEvery { sdk.getMigrationStateUnreconciled() } returns MigrationState.Complete
            assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        }

        fun observeWaitingReplacement() {
            coEvery { sdk.nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Waiting, null)
            coEvery { sdk.getMigrationStateUnreconciled() } returns
                MigrationState.InProgress(MigrationProgress(0, 1, null))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun forgetProcessCompletion(owner: String): Boolean {
        val field = Class.forName("co.electriccoin.zcash.work.MigrationSchedulerKt")
            .getDeclaredField("completedPlans")
        field.isAccessible = true
        return (field.get(null) as MutableSet<String>).remove(owner)
    }
}
