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
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    private val testGetSelectedWalletAccount: GetSelectedWalletAccountUseCase =
        mockk {
            coEvery { this@mockk() } returns testWalletAccount
            every { observe() } returns flowOf(testWalletAccount)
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
    fun restoredScannerRequiresTheLiveOwnerBoundSigningBatch() = runTest {
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl()
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl()
        val restored = vm(sdk, pendingSchedule, pendingPczts, FakeNavigationRouter())
        val collector = launch { restored.isScanReady.collect {} }
        advanceUntilIdle()
        assertEquals(false, restored.isScanReady.value)

        pendingSchedule.set(testAccountKeyId, schedule())
        pendingPczts.set(testAccountKeyId, pending(roundIndex = 0))
        advanceUntilIdle()
        assertEquals(true, restored.isScanReady.value)
        coVerify(exactly = 0) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
        collector.cancel()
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

            val sheet = assertNotNull(vm.failureSheet.value)
            assertTrue(router.forwardedRoutes.isEmpty())
            assertNotNull(pendingSchedule.get(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
            assertEquals(0, pendingPczts.get(testAccountKeyId)?.roundIndex)

            vm.onScanned("frame")
            advanceUntilIdle()
            assertSame(sheet, vm.failureSheet.value)
            sheet.onDismiss()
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
            assertEquals(listOf<Any>(MigrationScheduledArgs(testAccountKeyId)), router.replacedRoutes)
            // The final accumulated batch stays in the repositories — MigrationScheduledVM (the
            // navigation target) is what applies/stores/finalizes and clears them.
            assertNotNull(pendingSchedule.get(testAccountKeyId))
            assertEquals(1, pendingPczts.get(testAccountKeyId)?.roundIndex)
        }

    @Test
    fun outdatedFirmwareOnLaterRoundSkipsCheckAndProceeds() =
        runTest {
            val sdk = fakeSdk(firmwareVersion = byteArrayOf(2, 9, 9))
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule()) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply {
                        set(
                            testAccountKeyId,
                            PendingKeystoneMigrationPczts(
                                requestId = byteArrayOf(1, 2, 3),
                                splitUnsignedPczt = null,
                                transferUnsignedPczts = (0 until 36).map { it.toLong() to byteArrayOf(it.toByte()) },
                                roundIndex = 1,
                                accumulatedTransferSigned =
                                    (0 until 35).map { it.toLong() to byteArrayOf(it.toByte()) },
                            )
                        )
                    }
            val router = FakeNavigationRouter()
            val vm = vm(sdk, pendingSchedule, pendingPczts, router)

            vm.onScanned("frame")
            advanceUntilIdle()

            assertNull(vm.failureSheet.value)
            assertEquals(listOf<Any>(MigrationScheduledArgs(testAccountKeyId)), router.replacedRoutes)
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
            assertEquals(listOf<Any>(MigrationScheduledArgs(testAccountKeyId)), router.replacedRoutes)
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
                RuntimeException("database is locked")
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
            assertTrue(router.forwardedRoutes.isEmpty())

            // isProcessing reset to false in the catch — a second scan must not be silently
            // ignored by the re-entrancy guard.
            vm.onScanned("frame")
            advanceUntilIdle()

            coVerify(exactly = 2) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
        }

    @Test
    fun completingFirstOfTwoRoundsReplacesTheSignAndScanPair() = runTest {
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        coEvery { sdk.keystoneSigningRoundBudget() } returns
            cash.z.ecc.android.sdk.KeystoneSigningRoundBudget(1, 1, 1)
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply {
            set(testAccountKeyId, pending(roundIndex = 0).copy(
                transferUnsignedPczts = listOf(11L to byteArrayOf(9), 12L to byteArrayOf(6)),
            ))
        }
        val router = FakeNavigationRouter()
        vm(sdk, pendingSchedule, pendingPczts, router).onScanned("frame")
        advanceUntilIdle()

        val nextSign = MigrationKeystoneSignArgs(MigrationMode.IMMEDIATE, testAccountKeyId)
        assertEquals(listOf<Any>(nextSign), router.replacedRoutes)
        assertEquals(MigrationKeystoneSignArgs::class, router.replacementOrigin)
        val next = assertNotNull(pendingPczts.peek(testAccountKeyId))
        assertEquals(1, next.roundIndex)
        assertEquals(listOf(11L), next.accumulatedTransferSigned.map { it.first })
    }

    @Test
    fun returningToTheSameScannerDuringSignatureApplicationKeepsTheOriginalRound() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val original = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(11L to byteArrayOf(0)),
        )
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, original) }
        val firstVisit = ActiveNavigationEntry("scan", null, foregroundActivation = 1)
        val entry = MutableStateFlow<ActiveNavigationEntry?>(firstVisit)
        val router = FakeNavigationRouter(entry)
        val entered = CompletableDeferred<Unit>()
        val signature = CompletableDeferred<KeystoneBatchSignedPczts>()
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        coEvery { sdk.applyKeystoneBatchSignatures(any(), any(), any()) } coAnswers {
            entered.complete(Unit)
            signature.await()
        }
        val vm = vm(sdk, pendingSchedule, pendingPczts, router, sourceEntryId = "scan")
        vm.onScanned("frame", firstVisit)
        runCurrent()
        assertTrue(entered.isCompleted)

        entry.value = firstVisit.copy(hostResumed = false, foregroundActivation = 2)
        val returned = firstVisit.copy(foregroundActivation = 3)
        entry.value = returned
        signature.complete(KeystoneBatchSignedPczts(null, listOf(Pczt(byteArrayOf(1)))))
        advanceUntilIdle()

        assertSame(original, pendingPczts.peek(testAccountKeyId))
        assertTrue(router.replacedRoutes.isEmpty())

        vm.onScanned("frame", firstVisit)
        advanceUntilIdle()
        assertSame(original, pendingPczts.peek(testAccountKeyId))

        vm.onScanned("frame", returned)
        advanceUntilIdle()
        assertTrue(assertNotNull(pendingPczts.peek(testAccountKeyId)).isFullySigned)
        assertEquals(listOf<Any>(MigrationScheduledArgs(testAccountKeyId)), router.replacedRoutes)
        coVerify(exactly = 2) { sdk.resetKeystoneSignBatchDecoder() }
    }

    @Test
    fun aDecoderResetFromAPreviousVisitDoesNotDecodeItsFrame() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val original = pending(0)
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, original) }
        val firstVisit = ActiveNavigationEntry("scan", null, foregroundActivation = 1)
        val entry = MutableStateFlow<ActiveNavigationEntry?>(firstVisit)
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val reset = CompletableDeferred<Unit>()
        var resets = 0
        coEvery { sdk.resetKeystoneSignBatchDecoder() } coAnswers {
            if (++resets == 1) reset.await()
        }
        val router = FakeNavigationRouter(entry)
        val vm = vm(sdk, pendingSchedule, pendingPczts, router, sourceEntryId = "scan")
        vm.onScanned("old frame", firstVisit)
        runCurrent()
        assertEquals(1, resets)

        entry.value = firstVisit.copy(foregroundActivation = 2, hostResumed = false)
        val returned = firstVisit.copy(foregroundActivation = 3)
        entry.value = returned
        reset.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.decodeKeystoneSignBatchPart(any(), any()) }
        assertSame(original, pendingPczts.peek(testAccountKeyId))
        assertTrue(router.replacedRoutes.isEmpty())

        vm.onScanned("new frame", returned)
        advanceUntilIdle()
        assertTrue(assertNotNull(pendingPczts.peek(testAccountKeyId)).isFullySigned)
        assertEquals(2, resets)
    }

    @Test
    fun multipartFramesUseTheSdkWhoseDecoderWasResetForTheBatch() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val sdk = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val unrelated = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        coEvery { sdk.decodeKeystoneSignBatchPart("part one", any()) } returns
            KeystoneBatchDecodeResult(complete = false, progress = 50, data = null, firmwareVersion = null)
        var acquisitions = 0
        val vm = vm(sdk, pendingSchedule, pendingPczts, FakeNavigationRouter(), acquire = {
            if (++acquisitions == 1) sdk else unrelated
        })

        vm.onScanned("part one")
        advanceUntilIdle()
        assertEquals(50, vm.state.value.progress)
        vm.onScanned("part two")
        advanceUntilIdle()

        assertEquals(1, acquisitions)
        coVerify(exactly = 1) { sdk.resetKeystoneSignBatchDecoder() }
        coVerify(exactly = 1) { sdk.decodeKeystoneSignBatchPart("part two", any()) }
        coVerify(exactly = 0) { unrelated.decodeKeystoneSignBatchPart(any(), any()) }
        assertTrue(assertNotNull(pendingPczts.peek(testAccountKeyId)).isFullySigned)
    }

    @Test
    fun aNewWalletGrantStartsAFreshDecoderEvenForTheSameVisitAndBatch() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val original = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        val replacement = fakeSdk(firmwareVersion = byteArrayOf(3, 0, 2))
        coEvery { original.decodeKeystoneSignBatchPart("part one", any()) } returns
            KeystoneBatchDecodeResult(complete = false, progress = 50, data = null, firmwareVersion = null)
        var walletGrant = 1
        val vm = vm(
            original, pendingSchedule, pendingPczts, FakeNavigationRouter(),
            acquire = { if (walletGrant == 1) original else replacement },
            captureWalletAccess = {
                val captured = walletGrant
                { walletGrant == captured }
            },
        )

        vm.onScanned("part one")
        advanceUntilIdle()
        assertEquals(50, vm.state.value.progress)
        walletGrant = 2
        vm.onScanned("new grant")
        advanceUntilIdle()

        coVerify(exactly = 0) { original.decodeKeystoneSignBatchPart("new grant", any()) }
        coVerify(exactly = 1) { replacement.resetKeystoneSignBatchDecoder() }
        coVerify(exactly = 1) { replacement.decodeKeystoneSignBatchPart("new grant", any()) }
    }

    @Test
    fun anOldFirmwareSheetClosesWithoutNavigatingAfterWalletAuthorityChanges() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val visit = ActiveNavigationEntry("scan", null, foregroundActivation = 1)
        val router = FakeNavigationRouter(MutableStateFlow(visit))
        var allowed = true
        val vm = vm(
            fakeSdk(firmwareVersion = byteArrayOf(2, 9, 9)), pendingSchedule, pendingPczts, router,
            sourceEntryId = "scan",
            captureWalletAccess = { { allowed } },
        )
        vm.onScanned("frame", visit)
        advanceUntilIdle()
        val sheet = assertNotNull(vm.failureSheet.value)

        allowed = false
        sheet.onDismiss()

        assertNull(vm.failureSheet.value)
        assertEquals(0, router.backCount)
    }

    @Test
    fun repeatingTheSameFailureAfterWalletAuthorityChangesReplacesTheOldSheet() = runTest {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending(0)) }
        val visit = ActiveNavigationEntry("scan", null, foregroundActivation = 1)
        val router = FakeNavigationRouter(MutableStateFlow(visit))
        var walletGrant = 1
        val vm = vm(
            fakeSdk(firmwareVersion = byteArrayOf(2, 9, 9)), pendingSchedule, pendingPczts, router,
            sourceEntryId = "scan",
            captureWalletAccess = {
                val captured = walletGrant
                { walletGrant == captured }
            },
        )
        vm.onScanned("frame", visit)
        advanceUntilIdle()
        val original = assertNotNull(vm.failureSheet.value)

        walletGrant = 2
        vm.onScanned("frame", visit)
        advanceUntilIdle()
        val current = assertNotNull(vm.failureSheet.value)
        original.onDismiss()
        assertSame(current, vm.failureSheet.value)
        assertEquals(0, router.backCount)

        current.onDismiss()
        assertNull(vm.failureSheet.value)
        assertEquals(1, router.backCount)
    }

    private fun vm(
        sdk: OrchardMigrationSdk,
        pendingSchedule: PendingMigrationScheduleRepositoryImpl,
        pendingPczts: PendingKeystoneMigrationPcztsRepositoryImpl,
        router: FakeNavigationRouter,
        sourceEntryId: String? = null,
        acquire: suspend () -> OrchardMigrationSdk = { sdk },
        captureWalletAccess: () -> (() -> Boolean) = { { true } },
    ) = MigrationKeystoneScanVM(
        args = MigrationKeystoneScanArgs(mode = MigrationMode.IMMEDIATE),
        getOrchardMigrationSdk = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { this@mockk(testAccountKeyId) } coAnswers { acquire() }
        },
        getSelectedWalletAccount = testGetSelectedWalletAccount,
        pendingSchedule = pendingSchedule,
        pendingKeystonePczts = pendingPczts,
        navigationRouter = router,
        sourceEntryId = sourceEntryId,
        walletActionAccess = mockk<WalletActionAccess> {
            coEvery { this@mockk.capture(any<WalletAccount>()) } answers { captureWalletAccess() }
        },
    )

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

    private class FakeNavigationRouter(
        override val activeEntry: MutableStateFlow<ActiveNavigationEntry?> = MutableStateFlow(null),
    ) : NavigationRouter {
        var backCount = 0
            private set
        val forwardedRoutes = mutableListOf<Any>()
        val replacedRoutes = mutableListOf<Any>()
        var replacementOrigin: KClass<*>? = null
            private set

        override fun forward(vararg routes: Any) {
            forwardedRoutes.addAll(routes)
        }

        override fun replace(vararg routes: Any) { replacedRoutes.addAll(routes) }

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) {
            replacementOrigin = route
            replacedRoutes.addAll(routes)
        }

        override fun back() {
            backCount++
        }

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
            val current = activeEntry.value ?: return
            val entry = mockk<NavBackStackEntry> { every { id } returns current.id }
            val command = block(entry) as? NavigationCommand.ForEntry ?: return
            val action = if (command.isStillAllowed()) command.buildCommand() else null
            when (action) {
                is NavigationCommand.ReplaceFrom -> {
                    replacementOrigin = action.route
                    replacedRoutes.addAll(action.routes)
                }
                NavigationCommand.Back -> back()
                else -> Unit
            }
            command.acknowledge(action != null)
        }

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
