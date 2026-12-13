package co.electriccoin.zcash.work

import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import android.content.Context
import android.content.SharedPreferences
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationSdkLookup
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.Test
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class MigrationWorkerOwnershipTest {
    private val noBackup = Files.createTempDirectory("migration-worker-owner-fixture")

    @AfterTest
    fun removeFixtureDirectory() {
        Files.delete(noBackup)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theCurrentWorkerWaitsForItsSuccessorAndRetriesIfTheAppendFails() = runTest {
        val owner = "successor-fixture-owner"
        val workerId = UUID.fromString("00000000-0000-0000-0000-000000000050")
        val childId = UUID.fromString("00000000-0000-0000-0000-000000000051")
        val workId = MigrationScheduler.workId(owner)
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns workerId
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
        }
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val failed = SettableFuture.create<Operation.State.SUCCESS>()
        val acknowledged = SettableFuture.create<Operation.State.SUCCESS>()
        val manager = mockk<WorkManager> {
            every { getWorkInfosForUniqueWork(workId) } returns Futures.immediateFuture(emptyList<WorkInfo>())
            every { enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>()) } returnsMany
                listOf(futureOperation(failed), futureOperation(acknowledged))
        }
        val sdk = mockk<OrchardMigrationSdk>()
        startKoin {
            modules(module {
                single { mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) } }
                single { mockk<MigrationNotifier>(relaxed = true) }
                single {
                    mockk<GetOrchardMigrationSdkUseCase> {
                        coEvery { lookup(owner) } returns MigrationSdkLookup.Ready(sdk)
                    }
                }
                single {
                    mockk<MigrationDriveOnce> {
                        coEvery { run(sdk, owner) } returnsMany listOf(
                            DriveOnceResult.LockBusy(30.seconds),
                            DriveOnceResult.NextWake(30.seconds),
                            DriveOnceResult.NextWake(30.seconds)
                        )
                    }
                }
            })
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val worker = MigrationWorker(context, params)
            val first = async { worker.doWork() }
            runCurrent()
            assertFalse(first.isCompleted)
            verify(exactly = 0) { editor.putLong("next_wake_at_$owner", any()) }
            failed.setException(IOException("Cannot persist the next wake"))
            assertEquals(Result.retry(), first.await())
            verify(exactly = 1) { editor.putLong("next_wake_at_$owner", any()) }
            verify(exactly = 1) { editor.putString("next_wake_request_$owner", "$workerId:1") }

            val second = async { worker.doWork() }
            runCurrent()
            assertFalse(second.isCompleted)
            acknowledged.set(Operation.SUCCESS)
            assertEquals(Result.success(), second.await())
            verify(exactly = 2) { editor.putLong("next_wake_at_$owner", any()) }
            verify(exactly = 2) {
                manager.enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>())
            }

            val retained = mockk<WorkInfo> {
                every { state } returns WorkInfo.State.BLOCKED
                every { id } returns childId
                every { initialDelayMillis } returns 75_000L
                every { runAttemptCount } returns 0
            }
            every { manager.getWorkInfosForUniqueWork(workId) } returns Futures.immediateFuture(listOf(retained))
            val restartedAt = System.currentTimeMillis()
            assertEquals(Result.success(), worker.doWork())
            verify(exactly = 3) { editor.putLong("next_wake_at_$owner", any()) }
            verify { editor.putLong("next_wake_at_$owner", more(restartedAt + 74_999)) }
            verify { editor.putString("next_wake_request_$owner", childId.toString() + ":0") }
            verify(exactly = 2) {
                manager.enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>())
            }
        } finally {
            failed.cancel(false)
            acknowledged.cancel(false)
            unmockkObject(WorkManager.Companion)
            stopKoin()
        }
    }

    @Test
    fun repairingAKeptRetryUsesTheRetainedAttemptAndDeadline() = runTest {
        val owner = "kept-fixture-owner"
        val retainedId = UUID.fromString("00000000-0000-0000-0000-000000000053")
        val expectedWake = System.currentTimeMillis() + 70_000
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences> {
            every { edit() } returns editor
            every { getString(any(), null) } returns retainedId.toString() + ":0"
        }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val workId = MigrationScheduler.workId(owner)
        val retained = mockk<WorkInfo> {
            every { state } returns WorkInfo.State.ENQUEUED
            every { id } returns retainedId
            every { nextScheduleTimeMillis } returns expectedWake
            every { runAttemptCount } returns 1
        }
        val manager = mockk<WorkManager> {
            every { enqueueUniqueWork(workId, ExistingWorkPolicy.KEEP, any<OneTimeWorkRequest>()) } returns
                mockk<Operation> { every { result } returns Futures.immediateFuture(Operation.SUCCESS) }
            every { getWorkInfoById(any()) } returns Futures.immediateFuture(null)
            every { getWorkInfosForUniqueWork(workId) } returns Futures.immediateFuture(listOf(retained))
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            MigrationScheduler(context).scheduleIfMissing(owner)
            verify(exactly = 1) {
                manager.enqueueUniqueWork(workId, ExistingWorkPolicy.KEEP, any<OneTimeWorkRequest>())
            }
            verify { editor.putLong("next_wake_at_$owner", expectedWake) }
            verify { editor.putString("next_wake_request_$owner", retainedId.toString() + ":1") }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aDifferentWorkerStartDoesNotReplaceAConfirmedDelayedWake() = runTest {
        val owner = "delayed-fixture-owner"
        val workId = MigrationScheduler.workId(owner)
        var otherRunAt = -1L
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putLong("last_run_at_$owner", any()) } answers {
            otherRunAt = secondArg()
            editor
        }
        val prefs = mockk<SharedPreferences> {
            every { edit() } returns editor
            every { getString(any(), null) } returns null
            every { getLong("last_run_at_$owner", -1L) } answers { otherRunAt }
        }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val acknowledged = SettableFuture.create<Operation.State.SUCCESS>()
        val request = slot<OneTimeWorkRequest>()
        val expectedWake = System.currentTimeMillis() + 60_000L
        val pending = mockk<WorkInfo> {
            every { state } returns WorkInfo.State.ENQUEUED
            every { nextScheduleTimeMillis } returns expectedWake
            every { runAttemptCount } returns 0
        }
        val manager = mockk<WorkManager> {
            every { enqueueUniqueWork(workId, ExistingWorkPolicy.KEEP, capture(request)) } returns
                futureOperation(acknowledged)
            every { getWorkInfoById(any()) } returns Futures.immediateFuture(pending)
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val scheduling = async { MigrationScheduler(context).scheduleIfMissing(owner, 60.seconds) }
            runCurrent()
            assertFalse(scheduling.isCompleted)
            val requestId = UUID.fromString("00000000-0000-0000-0000-000000000052")
            MigrationWorkerHeartbeat.stampRun(context, owner, requestId, 0)
            assertTrue(otherRunAt > 0)
            acknowledged.set(Operation.SUCCESS)
            scheduling.await()
            verify { manager.getWorkInfoById(request.captured.id) }
            verify { editor.putString("next_wake_request_$owner", request.captured.id.toString() + ":0") }
            verify { editor.putLong("next_wake_at_$owner", expectedWake) }
        } finally {
            acknowledged.cancel(false)
            unmockkObject(WorkManager.Companion)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aStaleRecoverySnapshotCannotReplaceTheNewAlarm() = runTest {
        val owner = "replacement-fixture-owner"
        val oldRequest = UUID.fromString("00000000-0000-0000-0000-000000000054")
        val workId = MigrationScheduler.workId(owner)
        val request = slot<OneTimeWorkRequest>()
        val snapshot = SettableFuture.create<List<WorkInfo>>()
        val oldDue = System.currentTimeMillis() + 90_000L
        val newDue = oldDue - 60_000L
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val retained = mockk<WorkInfo> {
            every { id } returns oldRequest
            every { state } returns WorkInfo.State.ENQUEUED
            every { nextScheduleTimeMillis } returns oldDue
            every { runAttemptCount } returns 0
        }
        val replacement = mockk<WorkInfo> {
            every { state } returns WorkInfo.State.ENQUEUED
            every { nextScheduleTimeMillis } returns newDue
            every { runAttemptCount } returns 0
        }
        val manager = mockk<WorkManager> {
            every { getWorkInfosForUniqueWork(workId) } returns snapshot
            every { enqueueUniqueWork(workId, ExistingWorkPolicy.REPLACE, capture(request)) } returns
                mockk<Operation> { every { result } returns Futures.immediateFuture(Operation.SUCCESS) }
            every { getWorkInfoById(any()) } returns Futures.immediateFuture(replacement)
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val scheduler = MigrationScheduler(context)
            val oldWake = async { scheduler.reconcileScheduledWake(owner) }
            runCurrent()
            assertFalse(oldWake.isCompleted)
            scheduler.scheduleAndAwait(owner, 30.seconds)
            snapshot.set(listOf(retained))
            oldWake.await()

            verify(exactly = 1) { editor.putString("next_wake_request_$owner", request.captured.id.toString() + ":0") }
            verify(exactly = 1) { editor.putLong("next_wake_at_$owner", newDue) }
            verify(exactly = 0) { editor.putLong("next_wake_at_$owner", oldDue) }
        } finally {
            snapshot.cancel(false)
            unmockkObject(WorkManager.Companion)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aStaleAttemptSnapshotCannotReplaceTheRetryAlarm() = runTest {
        val owner = "retry-snapshot-owner"
        val request = UUID.fromString("00000000-0000-0000-0000-000000000056")
        val staleSnapshot = SettableFuture.create<List<WorkInfo>>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val pending = mockk<WorkInfo> {
            every { id } returns request
            every { state } returns WorkInfo.State.ENQUEUED
            every { nextScheduleTimeMillis } returns System.currentTimeMillis() + 90_000L
            every { runAttemptCount } returns 0
        }
        val manager = mockk<WorkManager> {
            every { getWorkInfosForUniqueWork(MigrationScheduler.workId(owner)) } returns staleSnapshot
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val scheduler = MigrationScheduler(context)
            val oldUpdate = async { scheduler.reconcileScheduledWake(owner) }
            runCurrent()
            val current = checkNotNull(MigrationScheduler.recordWorkerStart(context, owner, request, 1))
            MigrationScheduler.armRetry(context, owner, request, 1, current)
            staleSnapshot.set(listOf(pending))
            oldUpdate.await()

            verify(exactly = 1) { editor.putString("next_wake_request_$owner", "$request:2") }
            verify(exactly = 0) { editor.putString("next_wake_request_$owner", "$request:0") }
        } finally {
            staleSnapshot.cancel(false)
            unmockkObject(WorkManager.Companion)
        }
    }

    @Test
    fun authoritativeCompletionWithdrawsOnlyItsOwnFallback() = runTest {
        val owner = "live-completion-owner"
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val preferences = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns preferences
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Complete, null)
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.Complete
            coEvery { getMigrationState() } returnsMany listOf(
                MigrationState.ReadyToPropose, MigrationState.Complete, MigrationState.Complete,
            )
        }
        val drive = MigrationDriveOnce(
            applicationContext = context,
            migrationNotifier = notifier,
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            synchronizerProvider = mockk(),
            lastNetworkActivity = mockk(),
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        verify(exactly = 0) { editor.remove(any()) }
        verify(exactly = 0) { notifier.notifyMigrationComplete(owner) }
        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        verify(exactly = 1) { editor.remove("next_wake_at_$owner") }
        verify(exactly = 1) { editor.remove("next_wake_request_$owner") }
        verify(exactly = 1) { notifier.cancelStepDue(owner) }
        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        verify(exactly = 1) { notifier.notifyMigrationComplete(owner) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun workerEntryCannotDisplaceCompletionOwnershipWhileTheNativeReadSuspends() = runTest {
        val owner = "worker-entered-during-native-completion"
        val request = UUID.fromString("00000000-0000-0000-0000-000000000043")
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val preferences = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context> {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns preferences
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val completion = CompletableDeferred<MigrationState>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Complete, null)
            coEvery { getMigrationState() } coAnswers { completion.await() }
        }
        val drive = MigrationDriveOnce(
            applicationContext = context,
            migrationNotifier = notifier,
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            synchronizerProvider = mockk(),
            lastNetworkActivity = mockk(),
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )
        val live = async { drive.run(sdk, owner) }
        runCurrent()
        val workerVersion = checkNotNull(MigrationScheduler.recordWorkerStart(context, owner, request, 0))
        assertIs<DriveOnceResult.LockBusy>(drive.run(sdk, owner))

        completion.complete(MigrationState.Complete)
        assertEquals(DriveOnceResult.Terminal, live.await())
        MigrationScheduler(context).scheduleSuccessorAndAwait(owner, 30.seconds, workerVersion)
        assertNull(MigrationScheduler.recordWorkerStart(context, owner, request, 1))
        verify(exactly = 1) { editor.remove("next_wake_request_$owner") }
        verify(exactly = 1) { notifier.cancelStepDue(owner) }
    }

    @Test
    fun aWorkerDecisionFromBeforeCompletionCannotAppendASuccessor() = runTest {
        val owner = "finished-during-worker-handoff"
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context> {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val prior = MigrationScheduler.wakeVersion(owner)
        MigrationScheduler.withdrawCompletedFallback(context, owner) {}

        // No WorkManager instance or request may be created for the stale decision.
        MigrationScheduler(context).scheduleSuccessorAndAwait(owner, 30.seconds, prior)
        verify(exactly = 0) { editor.putLong(any(), any()) }
    }

    private fun futureOperation(result: SettableFuture<Operation.State.SUCCESS>): Operation =
        mockk { every { this@mockk.result } returns result }

    @Test
    fun workerKeepsItsWakeUntilTheWalletReturnsAndRetriesAnInterruptedDrive() = runTest {
        val account = AccountFixture.new(accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000056"))
        val owner = account.accountUuid.toStorageKeyId()
        val requestId = UUID.fromString("00000000-0000-0000-0000-000000000055")
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { edit() } returns editor }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns noBackup.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        fun worker(attempt: Int) = MigrationWorker(context, mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
            every { id } returns requestId
            every { runAttemptCount } returns attempt
        })
        val sdk = mockk<OrchardMigrationSdk>()
        val endpoint = LightWalletEndpoint("migration-wallet-fixture.invalid", 443, true)
        val candidate = mockk<PersistableWallet> {
            every { network } returns ZcashNetwork.Mainnet
            every { this@mockk.endpoint } returns endpoint
        }
        var readable = false
        val wallet = mockk<PersistableWalletProvider> {
            coEvery { getPersistableWallet(requireSdkAdmission = true) } answers { candidate.takeIf { readable } }
            coEvery { getPersistableWallet() } answers { candidate.takeIf { readable } }
        }
        val accountModel = mockk<WalletAccount> { every { sdkAccount } returns account }
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(accountModel))
        }
        val endpoints = mockk<LightWalletEndpointProvider> { every { getDecommissionedHosts() } returns emptySet() }
        val tor = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns true }
        val resolver = GetOrchardMigrationSdkUseCase(context, wallet, mockk(), accounts, mockk(), endpoints, tor)
        val drive = mockk<MigrationDriveOnce> {
            coEvery { run(sdk, owner) } throws IOException("SDK state temporarily unavailable") andThen
                DriveOnceResult.Terminal
        }
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        startKoin {
            modules(module {
                single { resolver }
                single { drive }
                single { reset }
                single { notifier }
            })
        }
        val manager = mockk<WorkManager>(relaxed = true)
        mockkObject(OrchardMigrationSdk.Companion, WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            coEvery {
                OrchardMigrationSdk.new(context, ZcashNetwork.Mainnet, endpoint, account.accountUuid)
            } returns sdk
            assertEquals(Result.retry(), worker(0).doWork())
            coVerify(exactly = 0) { OrchardMigrationSdk.new(any(), any(), any(), any()) }
            coVerify(exactly = 0) { drive.run(any(), any()) }
            verify(exactly = 0) { manager.cancelUniqueWork(MigrationScheduler.workId(owner)) }
            verify(exactly = 0) { notifier.cancel(owner) }
            verify(exactly = 0) { notifier.cancelStepDue(owner) }
            verify(exactly = 1) { editor.putString("next_wake_request_$owner", "$requestId:1") }
            readable = true
            assertEquals(Result.retry(), worker(1).doWork())
            verify(exactly = 1) { editor.putString("next_wake_request_$owner", "$requestId:2") }
            assertEquals(Result.success(), worker(2).doWork())
            verify(exactly = 2) { notifier.cancelStepDue(owner) }
            verify(exactly = 0) { editor.putString("next_wake_request_$owner", "$requestId:3") }
            coVerify(exactly = 3) { wallet.getPersistableWallet(requireSdkAdmission = true) }
            coVerify(exactly = 0) { wallet.getPersistableWallet() }
            coVerify(exactly = 2) {
                OrchardMigrationSdk.new(context, ZcashNetwork.Mainnet, endpoint, account.accountUuid)
            }
            coVerify(exactly = 2) { drive.run(sdk, owner) }
        } finally {
            unmockkObject(OrchardMigrationSdk.Companion, WorkManager.Companion)
            stopKoin()
        }
    }

    @Test
    fun resolverDistinguishesUnavailableWalletFromCancellation() = runTest {
        val wallet = mockk<PersistableWalletProvider> {
            coEvery { getPersistableWallet(requireSdkAdmission = true) } throws
                IOException("Wallet store temporarily unavailable") andThen null
        }
        val resolver = GetOrchardMigrationSdkUseCase(mockk(), wallet, mockk(), mockk(), mockk(), mockk(), mockk())
        val owner = "temporarily-unavailable-owner"

        assertEquals(MigrationSdkLookup.NotReady, resolver.lookup(owner))
        assertEquals(MigrationSdkLookup.NotReady, resolver.lookup(owner))
        coEvery { wallet.getPersistableWallet(requireSdkAdmission = true) } throws
            CancellationException("reset started")
        assertFailsWith<CancellationException> { resolver.lookup(owner) }
    }

    @Test
    fun coldResolverReturnsNotReadyWithoutWaitingForAccountHydration() = runTest {
        val wallet = mockk<PersistableWalletProvider> {
            coEvery { getPersistableWallet(requireSdkAdmission = true) } returns mockk()
        }
        val snapshot = MutableStateFlow<List<WalletAccount>?>(null)
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns snapshot
            coEvery { getAllAccounts() } coAnswers { awaitCancellation() }
        }
        val resolver = GetOrchardMigrationSdkUseCase(mockk(), wallet, mockk(), accounts, mockk(), mockk(), mockk())

        withTimeout(1.seconds) {
            assertEquals(MigrationSdkLookup.NotReady, resolver.lookup("cold-owner"))
            snapshot.value = emptyList()
            assertEquals(MigrationSdkLookup.NotReady, resolver.lookup("cold-owner"))
        }
        coVerify(exactly = 0) { accounts.getAllAccounts() }
    }

    @Test
    fun ownerlessLegacyWorkStopsBeforeResolvingAnAccount() = runTest {
        val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns Data.EMPTY
        }

        val worker = MigrationWorker(mockk<Context>(), parameters)
        assertEquals(Result.success(), worker.doWork())
    }

    @Test
    fun scheduledWorkerRetriesUntilItsOwnerRemovalCommits() = runTest {
        val key = "worker-retirement-owner"
        val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, key).build()
        }
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val resolver = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { lookup(key) } returns MigrationSdkLookup.RemovalManaged
        }
        startKoin {
            modules(module {
                single { reset }
                single { resolver }
            })
        }
        MigrationAccountRetirement.begin(key)
        try {
            val worker = MigrationWorker(mockk<Context>(), parameters)
            assertEquals(Result.retry(), worker.doWork())
            MigrationAccountRetirement.markRemoved(key)
            assertEquals(Result.success(), worker.doWork())
        } finally {
            MigrationAccountRetirement.restore(key)
            stopKoin()
        }
    }
}
