package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import androidx.work.Operation
import androidx.work.WorkManager
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.work.MigrationAccountRetirement
import co.electriccoin.zcash.work.MigrationScheduler
import co.electriccoin.zcash.work.MigrationWorkerHeartbeat
import com.google.common.util.concurrent.SettableFuture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MigrationRemovalRecoveryTest {
    private val testSdkAccount = AccountFixture.new(accountUuid = UUID(0L, 1L))
    private val ownerKey = testSdkAccount.accountUuid.toStorageKeyId()
    private val account: WalletAccount = mockk {
        every { sdkAccount } returns testSdkAccount
        every { isSpendable } returns true
        every { isSelected } returns true
    }

    @BeforeTest
    fun resetThrottle() {
        CheckMigrationRecoveryUseCase.resetRunThrottleForTests()
    }

    private fun useCase(
        sdk: OrchardMigrationSdk,
        context: Context,
        pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
        migrationNotifier: MigrationNotifier = mockk(relaxed = true),
        cancelRemovedWake: suspend (String) -> Unit = {},
        getWorkerRunState: suspend (String) -> MigrationWorkerRunState = { MigrationWorkerRunState.RUNNING },
        scheduleNow: suspend (String, Long) -> Unit = { _, _ -> },
        reconcileScheduledWake: suspend (String, Long) -> Unit = { _, _ -> },
        sync: Synchronizer = mockk { coEvery { getAccounts() } returns listOf(testSdkAccount) },
        isCurrentSync: () -> Boolean = { true },
        reset: MutableStateFlow<Boolean> = MutableStateFlow(false),
        transport: WalletTransportAccess = WalletTransportAccess(),
    ) = CheckMigrationRecoveryUseCase(
        getOrchardMigrationSdk = mockk { coEvery { fromHydratedAccounts(ownerKey) } returns sdk },
        persistableWalletProvider = mockk { coEvery { getPersistableWallet() } returns mockk(relaxed = true) },
        navigationRouter = mockk(relaxed = true),
        pendingMigrationTorFailureStorageProvider = pendingMigrationTorFailureStorageProvider,
        accountDataSource = mockk {
            every { allAccounts } returns MutableStateFlow(listOf(account))
            every { selectedAccount } returns MutableStateFlow(account)
            coEvery { confirmSelection(account) } returns mockk<ConfirmedAccountSelection> {
                every { canOperate() } answers { isCurrentSync() && !transport.isRetired(sync) }
            }
        },
        context = context,
        getWorkerRunState = getWorkerRunState,
        scheduleNow = scheduleNow,
        reconcileScheduledWake = reconcileScheduledWake,
        migrationLiveDriver = mockk(relaxed = true),
        migrationNotifier = migrationNotifier,
        synchronizerProvider = mockk {
            every { synchronizer } returns MutableStateFlow(sync)
            every { isCurrentEngine(sync) } answers { isCurrentSync() }
        },
        walletTransport = transport,
        resetPending = reset,
        cancelRemovedWake = cancelRemovedWake,
    )

    @Test
    fun foregroundRecoveryClearsGoneOwnerNoticesWithoutAWorkerAndRetainsTheSurvivingWake() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val heartbeat = removalPreferences(ownerKey, goneKey)
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(ownerKey) } returns null
        }
        val cancelled = mutableListOf<String>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        val scheduled = mutableListOf<String>()
        val reconciled = mutableListOf<String>()
        useCase(
            sdk = sdk,
            context = heartbeat,
            migrationNotifier = notifier,
            pendingMigrationTorFailureStorageProvider = savedRecovery,
            cancelRemovedWake = { cancelled += it },
            getWorkerRunState = { MigrationWorkerRunState.SCHEDULED },
            scheduleNow = { owner, _ -> scheduled += owner },
            reconcileScheduledWake = { owner, _ -> reconciled += owner },
        ).invoke()

        assertEquals(listOf(ownerKey), reconciled)
        verify(exactly = 1) { notifier.cancel(goneKey) }
        verify(exactly = 1) { notifier.cancelStepDue(goneKey) }
        verify(exactly = 0) { notifier.cancel(ownerKey) }
        verify(exactly = 0) { notifier.cancelStepDue(ownerKey) }
        assertEquals(listOf(goneKey), cancelled)
        assertEquals(emptyList(), scheduled)
        coVerify(exactly = 1) { savedRecovery.eraseAccountRecovery(goneKey) }
        coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(ownerKey) }
        assertFalse(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        assertFalse(MigrationWorkerHeartbeat.removalPending(heartbeat, ownerKey))
    }

    @Test
    fun failedRemovalCleanupKeepsItsMarkerAndDoesNotBlockOtherOwners() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val nextGoneKey = "00000000000000000000000000000003"
        val heartbeat = removalPreferences(goneKey, nextGoneKey)
        var writable = false
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(ownerKey) } returns MigrationBroadcastRecovery.legacy
            coEvery { eraseAccountRecovery(goneKey) } answers {
                if (!writable) throw IOException("fixture commit failure")
            }
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(
                transfers = listOf(
                    MigrationTransferState(
                        id = 1L,
                        isTransfer = true,
                        isSent = false,
                        isProved = true,
                        scheduledHeight = 100L,
                        anchorBoundaryHeight = null,
                        ready = true,
                        action = MigrationNextAction.BROADCAST,
                        blocker = null,
                    )
                ),
                tipHeight = 101L,
            )
        }
        val offered = mutableListOf<String>()
        val requestProgress = { owner: String, permits: () -> Boolean ->
            if (permits()) offered.add(owner)
            Unit
        }
        val coordinator = useCase(
            sdk = sdk,
            context = heartbeat,
            pendingMigrationTorFailureStorageProvider = savedRecovery,
        )

        coordinator(requestProgress)
        assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        assertFalse(MigrationWorkerHeartbeat.removalPending(heartbeat, nextGoneKey))
        assertEquals(listOf(ownerKey), offered)
        writable = true
        coordinator(requestProgress)
        assertFalse(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        coVerify(exactly = 1) { savedRecovery.eraseAccountRecovery(nextGoneKey) }
        coVerify(exactly = 2) { savedRecovery.eraseAccountRecovery(goneKey) }
    }

    @Test
    fun aReplacedEngineCannotAuthorizeErasingARemovedAccountsRecovery() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val heartbeat = removalPreferences(goneKey)
        var current = true
        val sync = mockk<Synchronizer> {
            coEvery { getAccounts() } answers {
                current = false
                listOf(testSdkAccount)
            }
        }
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(ownerKey) } returns null
        }

        useCase(
            sdk = mockk(relaxed = true),
            context = heartbeat,
            sync = sync,
            isCurrentSync = { current },
            pendingMigrationTorFailureStorageProvider = savedRecovery,
        ).invoke()

        assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(any()) }
    }

    @Test
    fun resetStartedDuringAccountReadLeavesTheRecoveryAndMarkerIntact() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val heartbeat = removalPreferences(goneKey)
        val reset = MutableStateFlow(false)
        val sync = mockk<Synchronizer> {
            coEvery { getAccounts() } answers {
                reset.value = true
                listOf(testSdkAccount)
            }
        }
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)

        useCase(
            sdk = mockk(relaxed = true),
            context = heartbeat,
            sync = sync,
            reset = reset,
            pendingMigrationTorFailureStorageProvider = savedRecovery,
        ).invoke()

        assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(any()) }
    }

    @Test
    fun aTransportRetiredEngineCannotSupplyTheAccountRoster() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val heartbeat = removalPreferences(goneKey)
        val sync = mockk<Synchronizer>()
        val transport = mockk<WalletTransportAccess> {
            coEvery { withStableEndpoint<Boolean>(any()) } coAnswers { firstArg<suspend () -> Boolean>().invoke() }
            every { isRetired(sync) } returns true
        }
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(ownerKey) } returns null
        }

        useCase(
            sdk = mockk(relaxed = true),
            context = heartbeat,
            sync = sync,
            transport = transport,
            pendingMigrationTorFailureStorageProvider = savedRecovery,
        ).invoke()

        assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
        coVerify(exactly = 0) { sync.getAccounts() }
        coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(any()) }
    }

    @Test
    fun retirementKeepsTheMarkerUntilWorkManagerAcknowledgesCancellation() = runTest {
        val goneKey = "00000000000000000000000000000002"
        val heartbeat = removalPreferences(goneKey)
        val requested = CompletableDeferred<Unit>()
        val failed = SettableFuture.create<Operation.State.SUCCESS>()
        val succeeded = SettableFuture.create<Operation.State.SUCCESS>().also { it.set(Operation.SUCCESS) }
        val operation = mockk<Operation> { every { result } returnsMany listOf(failed, succeeded) }
        val manager = mockk<WorkManager> {
            every { cancelUniqueWork(MigrationScheduler.workId(goneKey)) } answers {
                requested.complete(Unit)
                operation
            }
        }
        val savedRecovery = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(ownerKey) } returns null
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true) {
            every { cancelStepDue(goneKey) } answers {
                assertTrue(Thread.holdsLock(MigrationAccountRetirement))
            }
        }
        val coordinator = useCase(
            sdk = mockk(relaxed = true),
            context = heartbeat,
            migrationNotifier = notifier,
            cancelRemovedWake = MigrationScheduler(heartbeat)::cancelAndWait,
            pendingMigrationTorFailureStorageProvider = savedRecovery,
        )

        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(heartbeat) } returns manager
            val attempt = async { coordinator() }
            requested.await()
            MigrationAccountRetirement.keepWake(goneKey) {
                notifier.notifyMigrationFallback(goneKey, removalUnresolved = true)
            }
            verify(exactly = 0) { notifier.cancelStepDue(goneKey) }

            assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
            coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(goneKey) }

            failed.setException(IOException("fixture WorkManager cancellation failure"))
            attempt.await()
            verify(exactly = 0) { notifier.cancelStepDue(goneKey) }
            assertTrue(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
            coVerify(exactly = 0) { savedRecovery.eraseAccountRecovery(goneKey) }

            coordinator()
            assertFalse(MigrationWorkerHeartbeat.removalPending(heartbeat, goneKey))
            coVerify(exactly = 1) { savedRecovery.eraseAccountRecovery(goneKey) }
            verify(exactly = 2) { manager.cancelUniqueWork(MigrationScheduler.workId(goneKey)) }
            verify(exactly = 1) { notifier.cancelStepDue(goneKey) }
            verifyOrder {
                notifier.notifyMigrationFallback(goneKey, removalUnresolved = true)
                notifier.cancelStepDue(goneKey)
            }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }

}
