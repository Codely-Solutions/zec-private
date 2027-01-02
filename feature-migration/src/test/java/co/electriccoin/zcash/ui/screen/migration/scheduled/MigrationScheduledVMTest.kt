package co.electriccoin.zcash.ui.screen.migration.scheduled

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.toSnapshot
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsBackgroundExecutionAvailableProvider
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.design.R as DesignR
import co.electriccoin.zcash.ui.design.util.stringRes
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationScheduledVMTest {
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
    fun noPendingKeystoneBatchSkipsFinalizingImmediately() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(navigationRouter = router)
            vm.onSystemBack()
            coVerify(exactly = 0) { router.backToRoot() }
            advanceUntilIdle()
            assertFalse(vm.isFinalizing.value)
            vm.onSystemBack()
            coVerify(exactly = 1) { router.backToRoot() }
        }

    @Test
    fun openingAnotherAccountsCompletionKeepsAnInterruptedSigningSession() = runTest {
        val pending = PendingMigrationScheduleRepositoryImpl()
        val signatures = PendingKeystoneMigrationPcztsRepositoryImpl()
        val original = schedule()
        val signed = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(11L to byteArrayOf(2)),
            roundIndex = 1,
            accumulatedTransferSigned = listOf(11L to byteArrayOf(3)),
        )
        pending.set("other", original)
        signatures.set("other", signed)
        val vm = vm(pendingSchedule = pending, pendingKeystonePczts = signatures)
        advanceUntilIdle()
        assertFalse(vm.isFinalizing.value)
        assertTrue(pending.peek("other") === original)
        assertTrue(signatures.get("other") === signed)
    }

    @Test
    fun restoredUnsignedStepsCannotShowScheduledSuccess() = runTest {
        for (transfer in listOf(true, false)) {
            val snapshot = stepsAwaitingSignature(11, isTransfer = transfer).toSnapshot(100, 75, 0, null)
            val reader = mockk<GetMigrationSnapshotUseCase> {
                coEvery { this@mockk(testAccountKeyId) } returns snapshot
            }
            val router = mockk<NavigationRouter>(relaxed = true)
            val screen = vm(
                getMigrationSnapshot = reader,
                navigationRouter = router,
                errorStateMapper = ErrorMapperUseCase(mockk(), mockk()),
            )
            val state = screen.state.first { !it.isLoading && (it.content != null || it.error != null) }
            assertNull(state.content)
            val sheet = state.error as co.electriccoin.zcash.ui.common.model.LceError.BottomSheet
            assertEquals(stringRes(DesignR.string.migrationScheduled_signatureTitle), sheet.state.title)
            assertEquals(stringRes(DesignR.string.migrationScheduled_signatureBody), sheet.state.message)
            sheet.state.onBack()
            coVerify(exactly = 1) { router.backToRoot() }
        }
    }

    @Test
    fun interruptedSelectionKeepsRecoveryAvailable() = runTest {
        val selected = mockk<GetSelectedWalletAccountUseCase> {
            coEvery { this@mockk() } throws kotlinx.coroutines.CancellationException("Interrupted selection")
        }
        val vm = vm(getSelectedWalletAccount = selected)
        advanceUntilIdle()
        assertNotNull(vm.failureSheet.value?.onRetry)
    }

    @Test
    fun stalledSelectionCanExitWithoutScheduling() = runTest {
        val router = FakeNavigationRouter()
        val selected = mockk<GetSelectedWalletAccountUseCase> {
            coEvery { this@mockk() } coAnswers { kotlinx.coroutines.awaitCancellation() }
        }
        val vm = vm(getSelectedWalletAccount = selected, navigationRouter = router)
        advanceUntilIdle()
        assertNotNull(vm.failures.visible.first()).onDismiss()
        assertEquals(1, router.exits)
    }

    @Test
    fun missingSummaryCanReloadWithoutSchedulingAgain() = runTest {
        val snapshots = mockk<GetMigrationSnapshotUseCase>()
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        coEvery { snapshots(testAccountKeyId) } returns null andThen
            co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot(emptyList(), emptyList(), 0L)
        val vm = vm(
            getMigrationSnapshot = snapshots,
            errorStateMapper = ErrorMapperUseCase(mockk(), mockk()),
            finalizeMigrationSchedule = finalize,
        )
        val error = vm.state.first { it.error != null }.error
        val sheet = error as co.electriccoin.zcash.ui.common.model.LceError.BottomSheet
        sheet.state.primaryAction.onClick()
        advanceUntilIdle()
        assertNotNull(vm.state.first { it.content != null }.content)
        coVerify(exactly = 2) { snapshots(testAccountKeyId) }
        coVerify(exactly = 0) { finalize.finalizeCommittedSchedule(any(), any(), any(), any(), any()) }
    }

    @Test
    fun backgroundNotAvailableShowsHint() =
        runTest {
            val backgroundAvailable =
                mockk<IsBackgroundExecutionAvailableProvider> {
                    every { isAvailable() } returns false
                }
            val vm = vm(isBackgroundExecutionAvailable = backgroundAvailable)

            advanceUntilIdle()
            val state = vm.state.first { !it.isLoading }
            assertNotNull(
                state.content?.backgroundHint,
                "backgroundHint should not be null when background execution is unavailable",
            )
        }

    @Test
    fun backgroundAvailableHidesHint() =
        runTest {
            val backgroundAvailable =
                mockk<IsBackgroundExecutionAvailableProvider> {
                    every { isAvailable() } returns true
                }
            val vm = vm(isBackgroundExecutionAvailable = backgroundAvailable)

            advanceUntilIdle()
            val state = vm.state.first { !it.isLoading }
            assertNull(
                state.content?.backgroundHint,
                "backgroundHint should be null when background execution is available",
            )
        }

    @Test
    fun pendingKeystoneBatchIsAppliedStoredAndFinalizedThenCleared() =
        runTest {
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
                                transferUnsignedPczts = listOf(11L to byteArrayOf(9, 9)),
                                roundIndex = 1,
                                accumulatedTransferSigned = listOf(11L to byteArrayOf(1)),
                            )
                        )
                    }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { getMigrationTransferStates() } returns stepsAwaitingSignature(11)
            }
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val vm =
                vm(
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    finalizeMigrationSchedule = finalize,
                )

            advanceUntilIdle()

            assertFalse(vm.isFinalizing.value)
            coVerify(exactly = 1) { sdk.storeSignedSchedulePczts(any()) }
            // MOB-1669: the post-Keystone-scan path opts out of eagerly starting the live driver
            // here — see FinalizeMigrationScheduleUseCase's doc for why.
            coVerify(exactly = 1) {
                finalize.finalizeCommittedSchedule(any(), sdk, testAccountKeyId, any(), any())
            }
            assertNull(pendingSchedule.peek(testAccountKeyId))
            assertNull(pendingPczts.get(testAccountKeyId))
        }

    @Test
    fun lateBatchWithExpiredStepRequiresNewReview() = checkLateBatch(
        stepsAwaitingSignature(11, blocker = MigrationBlocker.EXPIRED)
    )

    @Test
    fun lateBatchWithChangedAmountCannotStoreOldSignatures() = checkLateBatch(
        stepsAwaitingSignature(11, amount = 200_000L)
    )

    @Test
    fun lateBatchWithRebuiltExpiryCannotStoreOldSignatures() = checkLateBatch(
        stepsAwaitingSignature(11, expiry = 350L)
    )

    private fun checkLateBatch(live: MigrationTransferStates) = runTest {
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val signed = signedBatch()
        val batches = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, signed) }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns live
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val screen = vm(
            pendingSchedule = plans,
            pendingKeystonePczts = batches,
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            finalizeMigrationSchedule = finalize,
        )
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.storeSignedSchedulePczts(any()) }
        coVerify(exactly = 0) { finalize.finalizeCommittedSchedule(any(), any(), any(), any(), any()) }
        val failure = assertNotNull(screen.failureSheet.value)
        assertNull(failure.onRetry)
        assertEquals(stringRes(DesignR.string.migrationReview_reviewAgain), failure.message)
    }

    @Test
    fun lateBatchMissedDismissKeepsAnExitAvailable() = runTest {
        val selected = mockk<GetSelectedWalletAccountUseCase> {
            coEvery { this@mockk() } throws IllegalStateException("selection unavailable")
        }
        val router = FakeNavigationRouter().apply { deliver = false }
        val screen = vm(getSelectedWalletAccount = selected, navigationRouter = router)
        advanceUntilIdle()
        val missed = assertNotNull(screen.failures.visible.first())
        missed.onDismiss()
        missed.onRetry?.invoke()
        advanceUntilIdle()
        assertTrue(screen.isFinalizing.value)
        assertNotNull(screen.failureSheet.value)
        screen.failures.setVisit(null)
        screen.failures.setVisit("schedule")
        router.deliver = true
        missed.onDismiss()
        missed.onRetry?.invoke()
        assertEquals(0, router.exits)
        coVerify(exactly = 1) { selected() }
        assertNotNull(screen.failures.visible.first()).onDismiss()
        assertEquals(1, router.exits)
        assertNull(screen.failureSheet.value)
    }

    private fun signedBatch() = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(11L to byteArrayOf(2)),
            roundIndex = 1,
            accumulatedTransferSigned = listOf(11L to byteArrayOf(3)),
        )

    @Test
    fun retryCannotAdoptAnotherSignedBatchForTheSameAccount() = runTest {
        val plans = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val signed = signedBatch()
        val batches = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, signed) }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns stepsAwaitingSignature(11)
            coEvery { storeSignedSchedulePczts(any()) } throws IllegalStateException("busy")
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val screen = vm(
            pendingSchedule = plans,
            pendingKeystonePczts = batches,
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            finalizeMigrationSchedule = finalize,
        )
        advanceUntilIdle()
        val replacement = signed.copy(requestId = byteArrayOf(4))
        batches.set(testAccountKeyId, replacement)
        assertNotNull(assertNotNull(screen.failureSheet.value).onRetry).invoke()
        advanceUntilIdle()
        assertNull(assertNotNull(screen.failureSheet.value).onRetry)
        assertTrue(batches.get(testAccountKeyId) === replacement)
        assertNotNull(plans.peek(testAccountKeyId))
        coVerify(exactly = 1) { sdk.storeSignedSchedulePczts(any()) }
        coVerify(exactly = 0) { finalize.finalizeCommittedSchedule(any(), any(), any(), any(), any()) }
    }

    @Test
    fun noteSplitRetriesStopAtTerminalFailures() {
        checkSplitRetry(TransferResult.Expired)
        checkSplitRetry(TransferResult.InvalidNote)
        checkSplitRetry(TransferResult.NetworkError(retryable = false))
    }

    private fun checkSplitRetry(terminal: TransferResult) =
        runTest {
            val pendingSchedule =
                PendingMigrationScheduleRepositoryImpl()
                    .apply { set(testAccountKeyId, schedule(withSplit = true)) }
            val pendingPczts =
                PendingKeystoneMigrationPcztsRepositoryImpl()
                    .apply {
                        set(
                            testAccountKeyId,
                            PendingKeystoneMigrationPczts(
                                requestId = byteArrayOf(1, 2, 3),
                                splitUnsignedPczt = byteArrayOf(5),
                                transferUnsignedPczts = emptyList(),
                                roundIndex = 1,
                                accumulatedSplitSigned = byteArrayOf(6),
                            )
                        )
                    }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationTransferStates() } returns MigrationTransferStates(
                        tipHeight = 100L,
                        transfers = stepsAwaitingSignature(4, isTransfer = false).transfers +
                            stepsAwaitingSignature(11, blocker = MigrationBlocker.DEPENDENCIES).transfers,
                    )
                    coEvery { storeSignedNoteSplitPczt(any(), any()) } returns
                        TransferResult.NetworkError(retryable = true)
                }
            var engineRunning = true
            val router = FakeNavigationRouter()
            var disconnectWhenReadingTor = true
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true) {
                every { requireRunningAnchorEngine(any()) } answers { check(engineRunning) }
            }
            val vm =
                vm(
                    navigationRouter = router,
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    finalizeMigrationSchedule = finalize,
                    // Relaxed mockk can't safely default a generic suspend fun's return type
                    // (throws ClassCastException on unstubbed call) — stub explicitly.
                    isMigrationTorEnabledStorageProvider = mockk {
                        coEvery { this@mockk.get(testAccountKeyId) } answers {
                            if (disconnectWhenReadingTor) engineRunning = false
                            false
                        }
                    },
                )

            advanceUntilIdle()

            coVerify(exactly = 0) { sdk.storeSignedNoteSplitPczt(any(), any()) }
            engineRunning = true
            disconnectWhenReadingTor = false
            assertNotNull(vm.failureSheet.value).onRetry?.invoke()
            advanceUntilIdle()

            assertEquals(
                stringRes(DesignR.string.migrationFailureMessage_networkError),
                assertNotNull(vm.failureSheet.value).message,
            )
            coVerify(exactly = 1) { sdk.storeSignedNoteSplitPczt(any(), any()) }
            coVerify(exactly = 0) { finalize.finalizeCommittedSchedule(any(), any(), any(), any(), any()) }
            // Still pending — a retry should be able to pick this back up.
            assertNotNull(pendingSchedule.peek(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
            coEvery { sdk.storeSignedNoteSplitPczt(any(), any()) } returns terminal
            assertNotNull(assertNotNull(vm.failureSheet.value).onRetry).invoke()
            advanceUntilIdle()
            val failure = assertNotNull(vm.failureSheet.value)
            assertNull(failure.onRetry)
            assertEquals(terminal is TransferResult.NetworkError, failure.checkActivity != null)
            if (terminal is TransferResult.NetworkError) {
                assertEquals(stringRes(DesignR.string.private_migration_check_status), failure.message)
                val old = assertNotNull(vm.failures.visible.first()?.checkActivity)
                vm.failures.setVisit(null)
                vm.failures.setVisit("schedule")
                old()
                assertTrue(router.replacements.isEmpty())
                assertNotNull(vm.failures.visible.first()?.checkActivity).invoke()
                assertEquals(listOf<Any>(ActivityHistoryArgs), router.replacements)
                coVerify(exactly = 2) { sdk.storeSignedNoteSplitPczt(any(), any()) }
            }
        }

    @Test
    fun unexpectedThrowDuringFinalizeShowsRetryableFailureSheetAndStaysFinalizing() =
        runTest {
            // Any unguarded throw in finalizeIfPendingKeystoneBatch (e.g. transient "database is
            // locked" from the migration engine mutex) must not crash the app right after the user
            // completes a physical Keystone signing ceremony — see the try/catch added around its
            // body. isFinalizing deliberately stays true so the screen keeps its loading state
            // under the failure sheet, rather than racing the snapshot flow against a schedule
            // that was never actually finalized.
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
                                transferUnsignedPczts = listOf(11L to byteArrayOf(9, 9)),
                                roundIndex = 1,
                                accumulatedTransferSigned = listOf(11L to byteArrayOf(1)),
                            )
                        )
                    }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationTransferStates() } returns stepsAwaitingSignature(11)
                    coEvery { storeSignedSchedulePczts(any()) } throws RuntimeException("database is locked")
                }
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    navigationRouter = router,
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    finalizeMigrationSchedule = finalize,
                )

            advanceUntilIdle()

            val failure = assertNotNull(vm.failures.visible.first())
            failure.onDismiss()
            failure.onRetry?.invoke()
            advanceUntilIdle()
            assertNull(vm.failureSheet.value)
            assertEquals(1, router.exits)
            coVerify(exactly = 1) { sdk.storeSignedSchedulePczts(any()) }
            assertTrue(vm.isFinalizing.value)
            coVerify(exactly = 0) { finalize.finalizeCommittedSchedule(any(), any(), any(), any(), any()) }
            // Still pending — a retry should be able to pick this back up.
            assertNotNull(pendingSchedule.peek(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
        }

    @Suppress("LongParameterList")
    private fun vm(
        getMigrationSnapshot: GetMigrationSnapshotUseCase =
            mockk {
                coEvery { this@mockk(testAccountKeyId) } returns
                    co.electriccoin.zcash.ui.common.model.migration
                        .LiveMigrationSnapshot(transfers = emptyList(), preparations = emptyList(), tipHeight = 0L)
            },
        isBackgroundExecutionAvailable: IsBackgroundExecutionAvailableProvider = mockk(relaxed = true),
        navigationRouter: NavigationRouter = FakeNavigationRouter(),
        errorStateMapper: ErrorMapperUseCase = mockk(relaxed = true),
        getSelectedWalletAccount: GetSelectedWalletAccountUseCase = testGetSelectedWalletAccount,
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase = mockk(relaxed = true),
        pendingSchedule: PendingMigrationScheduleRepositoryImpl = PendingMigrationScheduleRepositoryImpl(),
        pendingKeystonePczts: PendingKeystoneMigrationPcztsRepositoryImpl =
            PendingKeystoneMigrationPcztsRepositoryImpl(),
        finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase = mockk(relaxed = true),
        isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider = mockk(relaxed = true),
    ) = MigrationScheduledVM(
        access = mockk { every { capture() } returns { true } },
        getMigrationSnapshot = getMigrationSnapshot,
        navigationRouter = navigationRouter,
        errorStateMapper = errorStateMapper,
        isBackgroundExecutionAvailableProvider = isBackgroundExecutionAvailable,
        getSelectedWalletAccount = getSelectedWalletAccount,
        migrationWrites = mockk<MigrationWalletWrites> {
            val owner = MigrationWriteOwner(testAccountKeyId, 0, 0)
            every { captureSelected() } returns owner
            every { currentAccount(owner) } returns mockk(relaxed = true)
            coEvery { mutate<Any>(owner, any()) } coAnswers {
                secondArg<suspend (OrchardMigrationSdk) -> Any>().invoke(getOrchardMigrationSdk())
            }
        },
        pendingSchedule = pendingSchedule,
        pendingKeystonePczts = pendingKeystonePczts,
        finalizeMigrationSchedule = finalizeMigrationSchedule,
        isMigrationTorEnabledStorageProvider = isMigrationTorEnabledStorageProvider,
    ).also { it.failures.setVisit("schedule") }

    private fun stepsAwaitingSignature(
        id: Long,
        isTransfer: Boolean = true,
        amount: Long = 100_000L,
        expiry: Long = 300L,
        blocker: MigrationBlocker = MigrationBlocker.SIGNATURE,
    ) =
        MigrationTransferStates(
            tipHeight = if (blocker == MigrationBlocker.EXPIRED) 301L else 100L,
            transfers = listOf(MigrationTransferState(
                id = id,
                isTransfer = isTransfer,
                isSent = false,
                isProved = false,
                scheduledHeight = 200L,
                anchorBoundaryHeight = null,
                amountZatoshi = if (isTransfer) amount else null,
                expiryHeight = if (isTransfer) expiry else null,
                blocker = blocker,
                prepLayer = if (isTransfer) null else 0,
                prepIndex = if (isTransfer) null else 0,
            )),
        )

    private fun schedule(withSplit: Boolean = false) =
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
            preparations = if (withSplit) {
                listOf(
                    cash.z.ecc.android.sdk.PreparationStep(
                        id = 4L, layer = 0, index = 0, broadcastHeight = 200L, dependsOn = emptyList()
                    )
                )
            } else emptyList(),
            estimatedDurationHours = 1,
            proposalHandle = 0L,
        )

    private class FakeNavigationRouter : NavigationRouter {
        override fun forward(vararg routes: Any) = Unit

        override fun replace(vararg routes: Any) = Unit

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() = Unit

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

        var deliver = true
        var exits = 0
        val replacements = mutableListOf<Any>()

        override suspend fun sendVisit(block: (NavBackStackEntry?) -> NavigationCommand?) {
            if (!deliver) return
            val entry = mockk<NavBackStackEntry> { every { id } returns "schedule" }
            val command = block(entry) as? NavigationCommand.FromEntry ?: return
            when (val result = command.resolve(entry)) {
                NavigationCommand.BackToRoot -> backToRoot()
                is NavigationCommand.ReplaceAll -> replacements.addAll(result.routes)
                else -> Unit
            }
        }

        override fun backToRoot() {
            exits++
        }

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
