package co.electriccoin.zcash.work

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationSdkLookup
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class MigrationWorkerReadinessTest {
    @get:Rule
    val storage = TemporaryFolder()

    @Test
    fun workerStartingAfterLiveCompletionCannotRearmOnLockContention() = runTest {
        val owner = "retired"
        val prefs = mockk<SharedPreferences> { every { getString("wake_id_$owner", null) } returns null }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns storage.root
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
        }
        val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns java.util.UUID.randomUUID()
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
        }
        val resolver = mockk<GetOrchardMigrationSdkUseCase>()
        val ready = MigrationSdkLookup.Ready(mockk())
        coEvery { resolver.lookup(owner) } returns ready
        val drive = mockk<MigrationDriveOnce>()
        coEvery { drive.run(ready.sdk, owner, any(), any(), any()) } returns
            DriveOnceResult.LockBusy(kotlin.time.Duration.ZERO)
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        startKoin {
            modules(module {
                single { resolver }
                single { drive }
                single { notifier }
            })
        }
        try {
            MigrationScheduler.retireWake(owner)
            assertEquals(Result.success(), MigrationWorker(context, parameters).doWork())
            verify { prefs.getString("wake_id_$owner", null) }
            verify(exactly = 0) { prefs.edit() }
        } finally {
            stopKoin()
        }
    }

    @Test
    fun uncertainNativeOutcomeBacksOffWithoutReplayingOrRetargetingTheStep() = runTest {
        val owner = "scheduled-owner"
        val context = mockk<Context>(relaxed = true) { every { noBackupFilesDir } returns storage.root }
        val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
        }
        val resolver = mockk<GetOrchardMigrationSdkUseCase>()
        val ready = MigrationSdkLookup.Ready(mockk())
        coEvery { resolver.lookup(owner) } returns ready
        val drive = mockk<MigrationDriveOnce>()
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        startKoin {
            modules(module {
                single { resolver }
                single { drive }
                single { notifier }
            })
        }
        try {
            coEvery { drive.run(ready.sdk, owner, any(), any(), any()) } throws IllegalStateException("unknown")
            assertEquals(Result.retry(), MigrationWorker(context, parameters).doWork())
            coVerify(exactly = 1) { drive.run(ready.sdk, owner, any(), any(), any()) }
            coEvery { drive.run(ready.sdk, owner, any(), any(), any()) } throws CancellationException()
            assertFailsWith<CancellationException> { MigrationWorker(context, parameters).doWork() }
            coEvery { drive.run(ready.sdk, owner, any(), any(), any()) } coAnswers {
                storage.newFile("wallet-reset-progress").writeText("ERASE_SDK")
                error("owner retired")
            }
            assertEquals(Result.success(), MigrationWorker(context, parameters).doWork())
        } finally {
            stopKoin()
        }
    }

    @Test
    fun workerUsesOnlyTheRegisteredSpendingOwnerBeforeReceiversLoad() = runTest {
        val id = AccountUuid.new(ByteArray(16) { 3 })
        val key = id.toStorageKeyId()
        val other = AccountUuid.new(ByteArray(16) { 4 })
        val members = MutableStateFlow(AccountMembership(listOf(other, id), false, false, listOf(other)))
        val accounts = mockk<AccountDataSource> {
            every { membership } returns members
            every { allAccounts } returns MutableStateFlow(emptyList())
            every { completeAccounts } returns MutableStateFlow<List<WalletAccount>?>(null)
        }
        val wallet = mockk<PersistableWalletProvider> {
            every { readGeneration } returns MutableStateFlow(0L)
            coEvery { getPersistableWallet() } returns mockk(relaxed = true)
        }
        val transport = mockk<WalletSdkTransportGate> { every { isVerified(0L) } returns true }
        val resolver = GetOrchardMigrationSdkUseCase(
            mockk(), wallet, mockk(), accounts, mockk(relaxed = true), transport
        )
        assertEquals(MigrationSdkLookup.NotReady, resolver.lookup(key))
        members.value = members.value.copy(spendableIds = listOf(other, id))
        mockkObject(OrchardMigrationSdk.Companion)
        try {
            coEvery { OrchardMigrationSdk.new(any(), any(), any(), account = id) } returns mockk(relaxed = true)
            assertIs<MigrationSdkLookup.Ready>(resolver.lookup(key))
            val drive = mockk<MigrationDriveOnce> {
                every { isResetPending() } returns false
                coEvery { run(any(), key, any(), any(), any()) } returns DriveOnceResult.Terminal
            }
            val driver = MigrationLiveDriverImpl(drive, resolver::forRegisteredOwner, mockk(relaxed = true), this)
            driver.startIfNotRunning(key)
            testScheduler.advanceUntilIdle()
            coVerify(exactly = 1) { drive.run(any(), key, any(), any(), any()) }
        } finally {
            unmockkObject(OrchardMigrationSdk.Companion)
        }
    }

    @Test
    fun coldWorkerKeepsTheReminderUntilTheOwnerIsGone() = runTest {
        val owner = "cold-start-fixture-owner"
        val wake = "scheduled-wake"
        val scheduledAt = System.currentTimeMillis() - 300_000L
        var lastRun = -1L
        val editor = mockk<SharedPreferences.Editor>(relaxed = true) {
            every { putLong("last_run_at_$owner", any()) } answers {
                lastRun = secondArg()
                this@mockk
            }
        }
        val prefs = mockk<SharedPreferences> {
            every { edit() } returns editor
            every { getLong("next_wake_at_$owner", -1L) } returns scheduledAt
            every { getLong("last_run_at_$owner", -1L) } answers { lastRun }
            every { getString("wake_id_$owner", null) } returns wake
        }
        val context = mockk<Context>(relaxed = true) {
            every { noBackupFilesDir } returns storage.root
            every { getSystemService(Context.ALARM_SERVICE) } returns null
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
        }
        val wallet = mockk<PersistableWalletProvider> {
            every { readGeneration } returns MutableStateFlow(0L)
            coEvery { getPersistableWallet() } returns mockk()
        }
        val accounts = mockk<AccountDataSource> {
            every { membership } returns MutableStateFlow<AccountMembership?>(null)
            every { completeAccounts } returns MutableStateFlow<List<WalletAccount>?>(null)
        }
        val transport = mockk<WalletSdkTransportGate> {
            every { isVerified(0L) } returns true
        }
        val resolver = GetOrchardMigrationSdkUseCase(context, wallet, mockk(), accounts, mockk(), transport)
        val drive = mockk<MigrationDriveOnce>()
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val parameters = mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns Data.Builder().putString(MigrationScheduler.KEY_ACCOUNT_KEY_ID, owner).build()
        }
        val alarm = mockk<Intent> {
            every { getStringExtra(MigrationDueAlarmScheduler.EXTRA_ACCOUNT_KEY_ID) } returns owner
            every { getStringExtra(MigrationDueAlarmScheduler.EXTRA_WAKE_ID) } returns wake
        }
        val workManager = mockk<WorkManager>(relaxed = true)
        startKoin {
            modules(module {
                single { resolver }
                single { drive }
                single { notifier }
            })
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns workManager
            assertEquals(Result.retry(), MigrationWorker(context, parameters).doWork())
            coVerify(exactly = 0) { drive.run(any(), any(), any(), any(), any()) }
            MigrationTransferDueReceiver().onReceive(context, alarm)
            verify(exactly = 1) { notifier.notifyMigrationStepDue(owner) }
            verify(exactly = 0) { notifier.cancelStepDue(owner) }

            every { transport.isVerified(0L) } returns false
            assertEquals(Result.retry(), MigrationWorker(context, parameters).doWork())
            coVerify(exactly = 0) { drive.run(any(), any(), any(), any(), any()) }
            verify(exactly = 0) { notifier.cancel(owner) }

            coEvery { wallet.getPersistableWallet() } returns null
            assertEquals(Result.retry(), MigrationWorker(context, parameters).doWork())
            verify(exactly = 0) { workManager.cancelUniqueWork(MigrationScheduler.workId(owner)) }
            verify(exactly = 0) { notifier.cancelStepDue(owner) }
            verify(exactly = 0) { notifier.cancel(owner) }

            coEvery { wallet.getPersistableWallet() } returns mockk()
            every { transport.isVerified(0L) } returns true
            val remainingAccount = mockk<WalletAccount> {
                every { sdkAccount } returns Account.new(AccountUuid.new(ByteArray(16) { 1 }))
            }
            val complete = MutableStateFlow<List<WalletAccount>?>(null)
            val id = remainingAccount.sdkAccount.accountUuid
            every { accounts.membership } returns MutableStateFlow(AccountMembership(listOf(id), false, false))
            every { accounts.completeAccounts } returns complete
            assertEquals(Result.retry(), MigrationWorker(context, parameters).doWork())
            verify(exactly = 0) { workManager.cancelUniqueWork(MigrationScheduler.workId(owner)) }
            verify(exactly = 0) { notifier.cancel(owner) }
            complete.value = listOf(remainingAccount)
            assertEquals(Result.success(), MigrationWorker(context, parameters).doWork())
            verify(exactly = 1) { workManager.cancelUniqueWork(MigrationScheduler.workId(owner)) }
            verify(exactly = 1) { notifier.cancelStepDue(owner) }
            verify(exactly = 1) { notifier.cancel(owner) }
        } finally {
            unmockkObject(WorkManager.Companion)
            stopKoin()
        }
    }
}
