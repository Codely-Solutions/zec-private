package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.KeystoneBatchDecodeResult
import cash.z.ecc.android.sdk.KeystoneBatchSignedPczts
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.approveKeystonePlan
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationKeystoneScanVMTest {
    // Fixed test account — all tests use the same account key so the repo guard is satisfied.
    private val testSdkAccount =
        AccountFixture.new(
            accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
        )
    private val testAccountKeyId = testSdkAccount.accountUuid.toStorageKeyId()
    private val testWalletAccount: WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns testSdkAccount
        }
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun outdatedFirmwareOnFirstRoundBlocksWithoutNavigating() =
        runTest {
            val sdk = fakeSdk(firmwareVersion = byteArrayOf(2, 9, 9))
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule()) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply { set(testAccountKeyId, pending(roundIndex = 0)) }
            val router = FakeNavigationRouter()
            val vm = vm(sdk, pendingSchedule, pendingPczts, router)

            vm.onScanned("frame")
            advanceUntilIdle()

            assertNotNull(vm.failureSheet.value)
            assertTrue(router.replacedRoutes.isEmpty())
            assertNotNull(pendingSchedule.peek(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
            assertEquals(0, pendingPczts.get(testAccountKeyId)?.roundIndex)

            vm.failureSheet.value
                ?.onDismiss
                ?.invoke()
            assertNull(vm.failureSheet.value)
            assertEquals(1, router.backCount)
        }

    @Test
    fun upToDateFirmwareOnFirstRoundNavigatesToScheduled() =
        runTest {
            val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule()) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply { set(testAccountKeyId, pending(roundIndex = 0)) }
            val router = FakeNavigationRouter()
            val vm = vm(sdk, pendingSchedule, pendingPczts, router)

            vm.onScanned("frame")
            advanceUntilIdle()

            assertNull(vm.failureSheet.value)
            assertEquals(listOf<Any>(MigrationScheduledArgs), router.replacedRoutes)
            // The final accumulated batch stays in the repositories — MigrationScheduledVM (the
            // navigation target) is what applies/stores/finalizes and clears them.
            assertNotNull(pendingSchedule.peek(testAccountKeyId))
            assertEquals(1, pendingPczts.get(testAccountKeyId)?.roundIndex)
        }

    @Test
    fun twoRoundsKeepTheExactTransferOrderAndCheckFirmwareOnlyOnTheFirst() = runTest {
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl()
        val transfers = (0L..32L).map { it to byteArrayOf(it.toByte()) }
        batch.set(testAccountKeyId, pending(0).copy(transferUnsignedPczts = transfers))
        val router = FakeNavigationRouter()
        val scan = vm(sdk, plans, batch, router)
        scan.onScanned("incomplete")
        advanceUntilIdle()
        assertNotNull(scan.failureSheet.value)
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        scan.failureSheet.value?.onRetry?.invoke()
        coEvery { sdk.applyKeystoneBatchSignatures(any(), any(), any()) } returns
            KeystoneBatchSignedPczts(null, List(32) { Pczt(byteArrayOf(it.toByte())) })
        scan.onScanned("first")
        advanceUntilIdle()
        assertEquals(1, batch.get(testAccountKeyId)?.roundIndex)
        assertEquals(listOf<Any>(MigrationKeystoneSignArgs(MigrationMode.IMMEDIATE)), router.replacedRoutes)
        router.replacedRoutes.clear()
        val last = vm(fakeSdk(byteArrayOf(2, 9, 9)), plans, batch, router)
        last.onScanned("last")
        advanceUntilIdle()
        assertNull(last.failureSheet.value)
        assertEquals(listOf<Any>(MigrationScheduledArgs), router.replacedRoutes)
        val signed = batch.get(testAccountKeyId)?.accumulatedTransferSigned
        assertEquals(transfers.map { it.first }, signed?.map { it.first })
    }

    @Test
    fun backDuringHandoffWaitsForNavigationAndRemainsRetryableAfterTimeout() = runTest {
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        val vm = vm(sdk, plans, batch, router)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        router.gate = gate
        vm.onBack()
        advanceUntilIdle()
        assertEquals(0, router.backCount)
        router.beforeDelivery = {
            router.beforeDelivery = {}
            vm.onBack()
            vm.onBack()
        }
        vm.onScanned("frame")
        testScheduler.runCurrent()
        assertEquals(0, router.backCount)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, router.backCount)
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        assertTrue(router.replacedRoutes.isEmpty())
    }

    @Test
    fun lateSignatureCannotReplaceANewPlanForTheSameAccount() = runTest {
        val sdk = fakeSdk(byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        val scan = vm(sdk, plans, batch, router)
        val replacement = schedule()
        val unsigned = pending(0)
        router.beforeDelivery = {
            plans.approveKeystonePlan(testAccountKeyId, replacement, null, batch)
            batch.set(testAccountKeyId, unsigned)
        }
        scan.onScanned("late")
        advanceUntilIdle()
        assertTrue(router.replacedRoutes.isEmpty())
        assertTrue(plans.peek(testAccountKeyId) === replacement)
        assertTrue(batch.get(testAccountKeyId) === unsigned)
        assertNotNull(scan.failureSheet.value)
        assertNull(scan.failureSheet.value?.onRetry)
    }

    @Test
    fun leavingOrRelockingBeforeDeliveryPreservesTheUnsignedRound() = runTest {
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        var unlocked = true
        val vm = vm(sdk, plans, batch, router) { unlocked }
        router.beforeDelivery = { vm.endVisit() }
        vm.onScanned("frame")
        advanceUntilIdle()
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        vm.beginVisit("scan")
        router.beforeDelivery = { unlocked = false }
        vm.onScanned("frame")
        advanceUntilIdle()
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        assertTrue(router.replacedRoutes.isEmpty())
        unlocked = true
        router.beforeDelivery = {}
        vm.onScanned("frame")
        advanceUntilIdle()
        assertEquals(1, batch.get(testAccountKeyId)?.roundIndex)
        assertEquals(listOf<Any>(MigrationScheduledArgs), router.replacedRoutes)
    }

    @Test
    fun changedRevisionBeforeFirstFrameCannotReturnToAnOldSigningQr() = runTest {
        val sdk = fakeSdk(byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        val vm = vm(sdk, plans, batch, router, revision = 2)
        vm.onScanned("frame")
        vm.onBack()
        advanceUntilIdle()
        assertTrue(router.returnedHome)
        coVerify(exactly = 0) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
    }

    @Test
    fun changingAccountsClearsPartialProgressEvenWithoutAnotherFrame() = runTest {
        val sdk = fakeSdk(byteArrayOf(3, 0, 2))
        coEvery { sdk.decodeKeystoneSignBatchPart(any(), any()) } returns
            KeystoneBatchDecodeResult(complete = false, progress = 40, data = null, firmwareVersion = null)
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val observed = MutableStateFlow(true)
        val vm = vm(sdk, plans, batch, FakeNavigationRouter(), observed = observed)
        vm.onScanned("frame")
        advanceUntilIdle()
        assertEquals(40, vm.state.value.progress)
        observed.value = false
        advanceUntilIdle()
        assertNull(vm.state.value.progress)
        assertNull(assertNotNull(vm.failureSheet.value).onRetry)
    }

    @Test
    fun lostOwnershipAtDeliveryClearsProgressAndCannotRetryForAnotherAccount() = runTest {
        val sdk = fakeSdk(byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        var active = true
        val vm = vm(sdk, plans, batch, router, ownsRound = { active })
        router.beforeDelivery = { active = false }
        vm.onScanned("frame")
        advanceUntilIdle()
        assertNull(vm.state.value.progress)
        assertNull(assertNotNull(vm.failureSheet.value).onRetry)
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        assertTrue(router.replacedRoutes.isEmpty())
        vm.onScanned("old response")
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
        assertNotNull(vm.failureSheet.value).onDismiss()
        advanceUntilIdle()
        assertTrue(router.returnedHome)
    }

    @Test
    fun missedHandoffRequiresAnExplicitRetryAndAFreshDecoder() = runTest {
        val sdk = fakeSdk(byteArrayOf(3, 0, 2))
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val router = FakeNavigationRouter()
        val vm = vm(sdk, plans, batch, router)
        router.skipDelivery = true
        vm.onScanned("frame")
        advanceUntilIdle()
        val old = assertNotNull(vm.visibleFailure.first())
        old.onDismiss()
        advanceUntilIdle()
        router.skipDelivery = false
        old.onDismiss()
        assertNotNull(old.onRetry).invoke()
        advanceUntilIdle()
        assertEquals(0, router.backCount)
        val retry = assertNotNull(vm.visibleFailure.first()?.onRetry)
        assertNull(vm.state.value.progress)
        assertEquals(0, batch.get(testAccountKeyId)?.roundIndex)
        vm.onScanned("same frame")
        advanceUntilIdle()
        assertTrue(router.replacedRoutes.isEmpty())
        retry()
        vm.onScanned("fresh scan")
        advanceUntilIdle()
        assertEquals(listOf<Any>(MigrationScheduledArgs), router.replacedRoutes)
        coVerify(exactly = 2) { sdk.resetKeystoneSignBatchDecoder() }
    }

    @Test
    fun reEntrantScanAfterCompletedRoundIsIgnored() =
        runTest {
            // The Keystone device doesn't rotate/clear its response QR after being scanned, and
            // the camera's ImageAnalysis keeps re-decoding that still-visible frame. A round that
            // already completed successfully must not process a second identical scan — see the
            // isProcessing comment in MigrationKeystoneScanVM's hand-off branches for why: the
            // real-world failure this guards against crashed Rust's apply_batch_signatures with
            // "expected 0" when a stale, past-the-end roundIndex produced an all-empty slice.
            val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule()) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply { set(testAccountKeyId, pending(roundIndex = 0)) }
            val router = FakeNavigationRouter()
            val vm = vm(sdk, pendingSchedule, pendingPczts, router)

            vm.onScanned("frame")
            advanceUntilIdle()
            vm.onScanned("frame")
            advanceUntilIdle()

            coVerify(exactly = 1) { sdk.applyKeystoneBatchSignatures(any(), any(), any()) }
            assertEquals(listOf<Any>(MigrationScheduledArgs), router.replacedRoutes)
        }

    @Test
    fun unexpectedThrowShowsRetryableFailureSheetAndAllowsRescan() =
        runTest {
            // Any unguarded throw here (e.g. a transient "database is locked" from the migration
            // engine mutex) must not crash the app mid-ceremony — see the try/catch added around
            // onScanned's body. isProcessing must also reset so the still-visible QR can be
            // rescanned instead of getting permanently stuck behind the `if (isProcessing) return`
            // guard at the top of onScanned.
            val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
            coEvery { sdk.applyKeystoneBatchSignatures(any(), any(), any()) } throws
                RuntimeException("database is locked") andThenThrows
                kotlinx.coroutines.CancellationException("Interrupted by worker")
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule()) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply { set(testAccountKeyId, pending(roundIndex = 0)) }
            val router = FakeNavigationRouter()
            val vm = vm(sdk, pendingSchedule, pendingPczts, router)

            vm.onScanned("frame")
            advanceUntilIdle()

            assertNotNull(vm.failureSheet.value)
            assertTrue(router.replacedRoutes.isEmpty())

            vm.failureSheet.value?.onRetry?.invoke()
            vm.onScanned("frame")
            advanceUntilIdle()

            assertNotNull(vm.failureSheet.value?.onRetry)
            assertNull(vm.state.value.progress)
            coVerify(exactly = 2) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
        }

    private fun vm(
        sdk: OrchardMigrationSdk,
        pendingSchedule: PendingMigrationScheduleRepositoryImpl,
        pendingPczts: PendingKeystoneMigrationPcztsRepositoryImpl,
        router: FakeNavigationRouter,
        revision: Long = 0,
        observed: MutableStateFlow<Boolean> = MutableStateFlow(true),
        ownsRound: () -> Boolean = { observed.value },
        unlocked: () -> Boolean = { true },
    ) = MigrationKeystoneScanVM(
        access = mockk { every { capture() } returns unlocked },
        args = MigrationKeystoneScanArgs(MigrationMode.IMMEDIATE, pendingPczts.get(testAccountKeyId)?.scanId, 0, 0),
        getOrchardMigrationSdk = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { fromHydratedAccounts(testAccountKeyId) } returns sdk
        },
        migrationWrites = mockk<MigrationWalletWrites> {
            val owner = MigrationWriteOwner(testAccountKeyId, 0, revision)
            every { observeCurrent(owner) } returns observed
            every { captureSelected() } returns owner
            every { currentAccount(owner) } answers { if (ownsRound()) testWalletAccount else null }
            coEvery { updateForOwner(owner, any()) } coAnswers { secondArg<suspend () -> Boolean>().invoke() }
        },
        pendingSchedule = pendingSchedule,
        pendingKeystonePczts = pendingPczts,
        navigationRouter = router,
    ).apply { beginVisit("scan") }

    private fun fakeSdk(firmwareVersion: ByteArray?): OrchardMigrationSdk =
        mockk(relaxed = true) {
            coEvery { keystoneSigningRoundBudget() } returns
                cash.z.ecc.android.sdk
                    .KeystoneSigningRoundBudget(96, 16, 3)
            coEvery { decodeKeystoneSignBatchPart(any(), any()) } returns
                KeystoneBatchDecodeResult(
                    complete = true,
                    progress = 100,
                    data = ByteArray(1),
                    firmwareVersion = firmwareVersion,
                )
            coEvery { applyKeystoneBatchSignatures(any(), any(), any()) } returns
                KeystoneBatchSignedPczts(splitSignedPczt = null, transferSignedPczts = listOf(Pczt(byteArrayOf(0))))
        }

    private fun schedule() =
        MigrationSchedule(
            transfers =
                listOf(
                    TransferProposal(
                        id = 11L,
                        amountZatoshi = 100_000L,
                        anchorHeight = 100L,
                        nextExecutableAfterHeight = 200L,
                        expiryHeight = 300L,
                    )
                ),
            estimatedDurationHours = 1,
            proposalHandle = 0L,
        )

    private fun pending(roundIndex: Int) =
        PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1, 2, 3),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(11L to byteArrayOf(9, 9)),
            roundIndex = roundIndex,
        )

    private class FakeNavigationRouter : NavigationRouter {
        var returnedHome = false
        var backCount = 0
            private set
        val replacedRoutes = mutableListOf<Any>()
        override fun forward(vararg routes: Any) = error("Do not keep signed rounds on the stack")

        override fun replace(vararg routes: Any) = Unit

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() {
            backCount++
        }

        override fun backTo(route: KClass<*>) = Unit

        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun sendVisit(block: (NavBackStackEntry?) -> NavigationCommand?) {
            gate?.await()
            custom(block)
        }

        var beforeDelivery: () -> Unit = {}

        var skipDelivery = false

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
            if (skipDelivery) return
            val entry = mockk<NavBackStackEntry> { every { id } returns "scan" }
            val command = block(entry) as? NavigationCommand.FromEntry ?: return
            beforeDelivery()
            when (val result = command.resolve(entry)) {
                is NavigationCommand.ReplaceFrom -> {
                    assertTrue(result.route == MigrationKeystoneSignArgs::class)
                    replacedRoutes.addAll(result.routes)
                }
                NavigationCommand.BackToRoot -> returnedHome = true
                NavigationCommand.Back -> back()
                else -> Unit
            }
        }

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
