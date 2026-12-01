package co.electriccoin.zcash.ui.screen.migration.scheduled

import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsBackgroundExecutionAvailableProvider
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.work.MigrationDriveOnce
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationScheduledVMTest {
    private val testSdkAccount =
        AccountFixture.new(
            accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
        )
    private val testAccountKeyId = testSdkAccount.accountUuid.toStorageKeyId()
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
            val vm = vm()

            advanceUntilIdle()

            assertFalse(vm.isFinalizing.value)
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
    fun pendingKeystoneBatchSurvivesUnavailableAccountAndFinalizesAfterRetry() =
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
                                isFullySigned = true,
                                accumulatedTransferSigned = listOf(11L to byteArrayOf(1)),
                            )
                        )
                    }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                coEvery { getMigrationTransferStates() } returns sdkStates(sdkStep(11L))
            }
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            var accountAvailable = false
            val vm =
                vm(
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    finalizeMigrationSchedule = finalize,
                    accountAvailable = { accountAvailable },
                )

            advanceUntilIdle()

            assertNotNull(vm.finalizationError.value)
            assertNotNull(pendingSchedule.get(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
            coVerify(exactly = 0) { sdk.storeSignedSchedulePczts(any()) }
            accountAvailable = true
            vm.retryFinalization()
            advanceUntilIdle()

            assertFalse(vm.isFinalizing.value)
            coVerify(exactly = 1) { sdk.storeSignedSchedulePczts(any()) }
            // MOB-1669: the post-Keystone-scan path opts out of eagerly starting the live driver
            // here — see FinalizeMigrationScheduleUseCase's doc for why.
            coVerify(exactly = 1) { finalize(any(), any(), testAccountKeyId, startLiveDriverImmediately = false) }
            assertNull(pendingSchedule.get(testAccountKeyId))
            assertNull(pendingPczts.get(testAccountKeyId))
        }

    @Test
    fun failedNoteSplitStoreShowsRetryableFailureSheet() =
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
                                splitUnsignedPczt = byteArrayOf(5),
                                transferUnsignedPczts = emptyList(),
                                roundIndex = 1,
                                isFullySigned = true,
                                accumulatedSplitSigned = byteArrayOf(6),
                            )
                        )
                    }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns sdkStates(sdkStep(10L, isTransfer = false))
                    coEvery { storeSignedNoteSplitPczt(any(), any()) } returns
                        TransferResult.NetworkError(retryable = true)
                }
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val vm =
                vm(
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    finalizeMigrationSchedule = finalize,
                    // Relaxed mockk can't safely default a generic suspend fun's return type
                    // (throws ClassCastException on unstubbed call) — stub explicitly.
                    isMigrationTorEnabledStorageProvider =
                        mockk { coEvery { this@mockk.get(testAccountKeyId) } returns false },
                )

            advanceUntilIdle()

            assertNotNull(vm.failureSheet.value)
            coVerify(exactly = 0) { finalize(any(), any(), any()) }
            // Still pending — a retry should be able to pick this back up.
            assertNotNull(pendingSchedule.get(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
        }

    @Test
    fun authorityLostDuringTorReadCannotStoreOrSubmitTheSignedSplit() =
        runTest { assertSplitWaitsForAuthorityAndForeground(loseGrant = true) }

    @Test
    fun backgroundingDuringTorReadCannotStoreOrSubmitTheSignedSplit() =
        runTest { assertSplitWaitsForAuthorityAndForeground(loseGrant = false) }

    private fun TestScope.assertSplitWaitsForAuthorityAndForeground(loseGrant: Boolean) {
        val pendingSchedule = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, schedule()) }
        val pendingPczts = PendingKeystoneMigrationPcztsRepositoryImpl().apply {
            set(testAccountKeyId, PendingKeystoneMigrationPczts(
                requestId = byteArrayOf(1), splitUnsignedPczt = byteArrayOf(2), transferUnsignedPczts = emptyList(),
                roundIndex = 1, isFullySigned = true, accumulatedSplitSigned = byteArrayOf(3),
            ))
        }
        var current = true
        val entry = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("scheduled", null))
        val navigation = FakeNavigationRouter(entry)
        val authority = mockk<WalletActionAccess> {
            coEvery { this@mockk.capture(any<WalletAccount>()) } answers { { current } }
        }
        val route = mockk<IsMigrationTorEnabledStorageProvider> {
            coEvery { this@mockk.get(testAccountKeyId) } coAnswers {
                if (loseGrant) {
                    current = false
                } else {
                    entry.value = entry.value?.copy(hostResumed = false)
                }
                false
            }
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
            coEvery { getMigrationTransferStates() } returns sdkStates(sdkStep(10L, isTransfer = false))
        }
        val vm = vm(
            pendingSchedule = pendingSchedule, pendingKeystonePczts = pendingPczts,
            getOrchardMigrationSdk = migrationSdk(sdk),
            isMigrationTorEnabledStorageProvider = route, walletActionAccess = authority,
            navigationRouter = navigation, sourceEntryId = "scheduled",
        )
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.storeSignedNoteSplitPczt(any(), any()) }
        assertNotNull(vm.failureSheet.value)
        assertNotNull(pendingPczts.peek(testAccountKeyId))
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
                                isFullySigned = true,
                                accumulatedTransferSigned = listOf(11L to byteArrayOf(1)),
                            )
                        )
                    }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns sdkStates(sdkStep(11L))
                    coEvery { storeSignedSchedulePczts(any()) } throws
                        RuntimeException("database is locked") andThen Unit
                }
            val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val vm =
                vm(
                    pendingSchedule = pendingSchedule,
                    pendingKeystonePczts = pendingPczts,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    finalizeMigrationSchedule = finalize,
                )

            advanceUntilIdle()

            val sheet = assertNotNull(vm.failureSheet.value)
            assertTrue(vm.isFinalizing.value)
            coVerify(exactly = 0) { finalize(any(), any(), any()) }
            // Still pending — a retry should be able to pick this back up.
            assertNotNull(pendingSchedule.get(testAccountKeyId))
            assertNotNull(pendingPczts.get(testAccountKeyId))
            sheet.onDismiss()
            assertNull(vm.failureSheet.value)
            assertNotNull(vm.finalizationError.value)
            vm.retryFinalization()
            vm.retryFinalization()
            advanceUntilIdle()
            assertFalse(vm.isFinalizing.value)
            assertNull(vm.finalizationError.value)
            assertNull(pendingPczts.peek(testAccountKeyId))
            coVerify(exactly = 1) { finalize(any(), any(), testAccountKeyId, false) }
        }


    @Test
    fun missingSnapshotCanBeReadAgainWithoutFinalizingThePlan() = runTest {
        val snapshot = co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot(
            transfers = emptyList(), preparations = emptyList(), tipHeight = 1L
        )
        val vm = vm(
            getMigrationSnapshot = mockk {
                coEvery { this@mockk(testAccountKeyId) } returns null andThen snapshot
            },
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertFalse(vm.isFinalizing.value)
        assertFalse(vm.state.value.isLoading)
        assertNull(vm.state.value.content)
        vm.retrySnapshot()
        advanceUntilIdle()
        assertNotNull(vm.state.value.content)
        observer.cancel()
    }

    @Test
    fun retryContinuesAfterSplitOrScheduleSignatureHasAlreadyBeenStored() = runTest {
        val prepared = schedule()
        val schedules = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, prepared) }
        val batch = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = byteArrayOf(2),
            transferUnsignedPczts = listOf(11L to byteArrayOf(3)),
            accumulatedSplitSigned = byteArrayOf(4),
            accumulatedTransferSigned = listOf(11L to byteArrayOf(5)),
            isFullySigned = true,
        )
        val pczt = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, batch) }
        var splitStored = false
        var scheduleStored = false
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
            coEvery { getMigrationTransferStates() } answers {
                sdkStates(sdkStep(10L, isTransfer = false, hasSignature = splitStored),
                    sdkStep(11L, hasSignature = scheduleStored))
            }
            coEvery { storeSignedNoteSplitPczt(any(), any()) } answers {
                check(!splitStored)
                check(scheduleStored)
                splitStored = true
                TransferResult.NetworkError(retryable = true)
            }
            coEvery { storeSignedSchedulePczts(any()) } answers {
                check(!scheduleStored)
                scheduleStored = true
            }
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase> {
            coEvery { this@mockk(prepared, sdk, testAccountKeyId, false) } throws
                IllegalStateException("Synthetic scheduler failure") andThen Unit
        }
        val vm = vm(
            pendingSchedule = schedules, pendingKeystonePczts = pczt,
            getOrchardMigrationSdk = migrationSdk(sdk),
            finalizeMigrationSchedule = finalize,
            isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get(testAccountKeyId) } returns true },
        )

        advanceUntilIdle()
        assertNotNull(vm.finalizationError.value)
        assertTrue(pczt.observeReadyToFinalize(testAccountKeyId).first())
        assertFalse(pczt.observeReadyToFinalize("different-owner").first())
        vm.retryFinalization()
        advanceUntilIdle()
        assertNotNull(vm.finalizationError.value)
        vm.retryFinalization()
        advanceUntilIdle()
        assertNull(pczt.peek(testAccountKeyId))
        assertNull(schedules.peek(testAccountKeyId))
        coVerify(exactly = 1) { sdk.storeSignedNoteSplitPczt(any(), any()) }
        coVerify(exactly = 1) { sdk.storeSignedSchedulePczts(any()) }
        coVerify(exactly = 2) { finalize(prepared, sdk, testAccountKeyId, false) }
    }

    @Test
    fun terminalNativeSplitFailureCannotBeRetriedAsScheduled() = runTest {
        val reviewed = schedule()
        val schedules = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, reviewed) }
        val batch = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = byteArrayOf(2),
            transferUnsignedPczts = listOf(11L to byteArrayOf(3)),
            accumulatedSplitSigned = byteArrayOf(4),
            accumulatedTransferSigned = listOf(11L to byteArrayOf(5)),
            isFullySigned = true,
        )
        val pczt = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, batch) }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returnsMany listOf(
                MigrationState.InProgress(mockk(relaxed = true)),
                MigrationState.NotStarted,
            )
            coEvery { getMigrationTransferStates() } returns sdkStates(
                sdkStep(10L, isTransfer = false), sdkStep(11L, hasSignature = true),
            )
            coEvery { storeSignedNoteSplitPczt(any(), any()) } returns TransferResult.NetworkError(retryable = false)
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm = vm(
            pendingSchedule = schedules, pendingKeystonePczts = pczt,
            getOrchardMigrationSdk = migrationSdk(sdk),
            finalizeMigrationSchedule = finalize,
            isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get(testAccountKeyId) } returns true },
        )

        advanceUntilIdle()
        assertNotNull(vm.finalizationError.value)
        vm.retryFinalization()
        advanceUntilIdle()

        assertNotNull(vm.homeRecoveryMessage.value)
        assertNull(pczt.peek(testAccountKeyId))
        assertNull(schedules.peek(testAccountKeyId))
        coVerify(exactly = 1) { sdk.getMigrationTransferStates() }
        coVerify(exactly = 1) { sdk.storeSignedNoteSplitPczt(any(), any()) }
        coVerify(exactly = 0) { sdk.storeSignedSchedulePczts(any()) }
        coVerify(exactly = 0) { finalize(any(), any(), any(), any()) }
    }

    @Test
    fun expiredStepInAnActiveRunRetiresTheHandoffBeforeAnyWrite() = runTest {
        val pending = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(11L to byteArrayOf(2), 12L to byteArrayOf(3)),
            accumulatedTransferSigned = listOf(11L to byteArrayOf(4), 12L to byteArrayOf(5)),
            isFullySigned = true,
        )
        val batch = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set(testAccountKeyId, pending) }
        val plan = schedule()
        val schedules = PendingMigrationScheduleRepositoryImpl().apply { set(testAccountKeyId, plan) }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
            coEvery { getMigrationTransferStates() } returns sdkStates(
                sdkStep(11L, blocker = MigrationBlocker.EXPIRED), sdkStep(12L),
            )
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm = vm(
            pendingSchedule = schedules, pendingKeystonePczts = batch,
            getOrchardMigrationSdk = migrationSdk(sdk),
            finalizeMigrationSchedule = finalize,
        )
        advanceUntilIdle()

        assertNotNull(vm.homeRecoveryMessage.value)
        assertNull(vm.finalizationError.value)
        assertNull(batch.peek(testAccountKeyId))
        assertNull(schedules.peek(testAccountKeyId))
        coVerify(exactly = 0) { sdk.storeSignedSchedulePczts(any()) }
        coVerify(exactly = 0) { finalize(any(), any(), any(), any()) }
    }

    @Test
    fun restoredScheduledShowsKeystoneRecoveryWhenTheSdkStillNeedsSignatures() = runTest {
        val snapshot = co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot(
            transfers = listOf(
                co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer(
                    id = 11L, index = 0, amountZatoshi = 20_000L, scheduledHeight = 1L,
                    scheduledAt = kotlin.time.Instant.fromEpochSeconds(0), isSent = false, isProved = false,
                    action = null,
                    blocker = co.electriccoin.zcash.ui.common.model.migration.MigrationTransferBlocker.SIGNATURE,
                    expiryAt = null, minedHeight = null,
                )
            ),
            preparations = emptyList(), tipHeight = 1L,
        )
        val vm = vm(
            getMigrationSnapshot = mockk { coEvery { this@mockk(testAccountKeyId) } returns snapshot }
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()

        assertTrue(vm.needsKeystoneSignatures.value)
        assertNull(vm.state.value.content)
        observer.cancel()
    }

    private fun sdkStates(vararg steps: MigrationTransferState) =
        MigrationTransferStates(transfers = steps.toList(), tipHeight = 100L)

    private fun sdkStep(
        id: Long,
        isTransfer: Boolean = true,
        hasSignature: Boolean = false,
        blocker: MigrationBlocker = if (hasSignature) MigrationBlocker.SCHEDULE else MigrationBlocker.SIGNATURE,
    ) =
        MigrationTransferState(
            id = id,
            isTransfer = isTransfer,
            isSent = false,
            isProved = false,
            scheduledHeight = 200L,
            anchorBoundaryHeight = null,
            blocker = blocker,
            prepLayer = if (isTransfer) null else 0,
            prepIndex = if (isTransfer) null else 0,
        )

    private fun migrationSdk(sdk: OrchardMigrationSdk): GetOrchardMigrationSdkUseCase = mockk {
        coEvery { this@mockk(testAccountKeyId) } returns sdk
        coEvery { fromHydratedAccounts(testAccountKeyId) } returns sdk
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
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase = mockk { coEvery { this@mockk(any()) } returns null },
        pendingSchedule: PendingMigrationScheduleRepositoryImpl = PendingMigrationScheduleRepositoryImpl(),
        pendingKeystonePczts: PendingKeystoneMigrationPcztsRepositoryImpl =
            PendingKeystoneMigrationPcztsRepositoryImpl(),
        finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase = mockk(relaxed = true),
        isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider = mockk(relaxed = true),
        walletActionAccess: WalletActionAccess = mockk {
            coEvery { this@mockk.capture(any<WalletAccount>()) } returns { true }
        },
        sourceEntryId: String? = null,
        accountAvailable: () -> Boolean = { true },
    ) = MigrationScheduledVM(
        args = MigrationScheduledArgs(testAccountKeyId),
        getMigrationSnapshot = getMigrationSnapshot,
        navigationRouter = navigationRouter,
        errorStateMapper = errorStateMapper,
        isBackgroundExecutionAvailableProvider = isBackgroundExecutionAvailable,
        getOrchardMigrationSdk = getOrchardMigrationSdk,
        pendingSchedule = pendingSchedule,
        pendingKeystonePczts = pendingKeystonePczts,
        finalizeMigrationSchedule = finalizeMigrationSchedule,
        isMigrationTorEnabledStorageProvider = isMigrationTorEnabledStorageProvider,
        selectedAccount = mockk<GetSelectedWalletAccountUseCase> {
            val account = mockk<WalletAccount> { every { sdkAccount } returns testSdkAccount }
            every { current() } answers { account.takeIf { accountAvailable() } }
        },
        drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { withExclusiveAccess<Unit>(any(), any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
        },
        walletActionAccess = walletActionAccess,
        submissionTransport = fixtureSubmissionTransport(getOrchardMigrationSdk::fromHydratedAccounts),
        sourceEntryId = sourceEntryId,
    )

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

    private class FakeNavigationRouter(
        override val activeEntry: MutableStateFlow<ActiveNavigationEntry?> = MutableStateFlow(null),
    ) : NavigationRouter {
        override fun forward(vararg routes: Any) = Unit

        override fun replace(vararg routes: Any) = Unit

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() = Unit

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
