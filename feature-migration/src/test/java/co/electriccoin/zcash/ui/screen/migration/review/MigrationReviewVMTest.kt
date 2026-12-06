package co.electriccoin.zcash.ui.screen.migration.review

import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.NoteSplitProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.MigrationRecoveryTransfer
import co.electriccoin.zcash.ui.common.provider.migrationRecoveryStorage
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.ReviewedMigrationSchedule
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.migrationReviewDrive
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertIs
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewLoadingTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun proposalWaitingForTheDriverDoesNotOpenTheSdkAfterWalletAuthorityChanges() = runTest {
        val driveAvailable = CompletableDeferred<Unit>()
        var ownsWallet = true
        val lookup = migrationSdk(mockk())
        val drive = mockk<MigrationDriveOnce> {
            coEvery { withIdleDrive<Any>(any()) } coAnswers {
                driveAvailable.await()
                firstArg<suspend () -> Any>().invoke()
            }
        }
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = lookup,
            walletActionAccess = mockk {
                coEvery { this@mockk.capture(any<WalletAccount>()) } returns { ownsWallet }
            },
            migrationDrive = drive,
        )
        runCurrent()
        coVerify(exactly = 1) { drive.withIdleDrive<Any>(any()) }
        coVerify(exactly = 0) { lookup.fromHydratedAccounts(any()) }

        ownsWallet = false
        driveAvailable.complete(Unit)
        runCurrent()

        coVerify(exactly = 0) { lookup.fromHydratedAccounts(any()) }
        assertEquals(null, vm.state.value.content)
    }

    @Test
    fun splitProposalDoesNotContinueAfterItsReviewReturnsOnANewActivation() = runTest {
        val entry = ActiveNavigationEntry("review", null)
        val router = FakeNavigationRouter(entry.id)
        val pendingSplit = CompletableDeferred<NoteSplitProposal>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { isNoteSplitNeeded() } returns true
            coEvery { prepareNoteSplit() } coAnswers { pendingSplit.await() }
        }
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            sourceEntryId = entry.id,
        )
        runCurrent()
        coVerify(exactly = 1) { sdk.prepareNoteSplit() }

        router.activeEntry.value = entry.copy(foregroundActivation = 1)
        pendingSplit.complete(mockk { every { proposalHandle } returns 1L })
        runCurrent()

        coVerify(exactly = 0) { sdk.proposeMigrationTransfersFromSplit(any()) }
        assertEquals(null, vm.state.value.content)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewVMTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun immediateConfirmOnZashiAccountHandsSweepProposalToSharedSendPipeline() =
        runTest {
            val proposal =
                mockk<Proposal> {
                    coEvery { totalFeeRequired() } returns Zatoshi(1_000L)
                }
            val router = FakeNavigationRouter()
            val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
            val reviewed = MigrationSweepTransactionProposal(proposal)
            val account = spendable<ZodlAccount>()
            every { zashiProposalRepository.setMigrationSweepProposal(proposal) } returns reviewed
            val submitProposal = mockk<SubmitProposalUseCase>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getSelectedWalletAccount = selectedAccount(account),
                    getOrchardMigrationSdk = mockk {
                        val sdk = mockk<OrchardMigrationSdk> {
                            coEvery { proposeImmediateMigration() } returns proposal
                        }
                        coEvery { this@mockk(any<String>()) } returns sdk
                        coEvery { fromHydratedAccounts(any<String>()) } returns sdk
                    },
                    zashiProposalRepository = zashiProposalRepository,
                    submitProposal = submitProposal,
                )

            val collector = launch { vm.state.collect {} }
            advanceUntilIdle()
            assertNotNull(vm.state.value.content).onConfirm()
            advanceUntilIdle()
            collector.cancel()

            // IMMEDIATE confirm on a Zashi account no longer signs/broadcasts in this VM — it adopts the
            // send-max sweep proposal into the shared send pipeline (SubmitProposalUseCase owns biometrics,
            // broadcast, and the Transaction Progress navigation).
            coVerifyOrder {
                zashiProposalRepository.setMigrationSweepProposal(proposal)
                submitProposal(reviewed, reviewedOwner = account.sdkAccount.accountUuid)
            }
        }

    @Test
    fun immediateConfirmOnKeystoneAccountAdoptsIntoKeystoneRepositoryAndNavigatesToSign() =
        runTest {
            val proposal =
                mockk<Proposal> {
                    coEvery { totalFeeRequired() } returns Zatoshi(1_000L)
                }
            val router = FakeNavigationRouter()
            val adopted = MigrationSweepTransactionProposal(proposal)
            var authorityCurrent = true
            val approval = slot<() -> Boolean>()
            val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true) {
                every { setMigrationSweepProposal(proposal) } returns adopted
                every { transactionProposal } returns MutableStateFlow(adopted)
                every { activateReviewedMigration(adopted, capture(approval)) } returns true
            }
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = mockk {
                        val sdk = mockk<OrchardMigrationSdk> {
                            coEvery { proposeImmediateMigration() } returns proposal
                        }
                        coEvery { this@mockk(any<String>()) } returns sdk
                        coEvery { fromHydratedAccounts(any<String>()) } returns sdk
                    },
                    keystoneProposalRepository = keystoneProposalRepository,
                    walletActionAccess = mockk<WalletActionAccess> {
                        coEvery { this@mockk.capture(any<WalletAccount>()) } answers { { authorityCurrent } }
                    },
                    getSelectedWalletAccount =
                        mockk {
                            coEvery { this@mockk() } returns spendable<KeystoneAccount>()
                            every { observe() } returns
                                flowOf(spendable<KeystoneAccount>())
                        },
                )

            val collector = launch { vm.state.collect {} }
            advanceUntilIdle()
            assertNotNull(vm.state.value.content).onConfirm()
            advanceUntilIdle()
            collector.cancel()

            coVerifyOrder {
                keystoneProposalRepository.setMigrationSweepProposal(proposal)
                keystoneProposalRepository.prepareReviewedMigration(adopted, any(), any())
            }
            assertEquals(
                listOf<Any>(SignKeystoneTransactionArgs),
                router.forwardedRoutes,
            )
            assertTrue(approval.captured())
            authorityCurrent = false
            assertFalse(approval.captured())
        }

    // Covers item 5 of the plan-update/expired-transfer fixes: restartCurrentMigrationStep()'s own
    // doc requires its returned schedule to go through this normal confirmation flow rather than
    // being discarded in favor of an independently re-proposed one.
    @Test
    fun automaticModeReusesPendingRestartScheduleInsteadOfProposingAFreshOne() =
        runTest {
            val router = FakeNavigationRouter()
            val restartSchedule =
                MigrationSchedule(
                    transfers =
                        listOf(
                            TransferProposal(
                                id = 100L,
                                amountZatoshi = 900_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 100L,
                                expiryHeight = 200L,
                            )
                        ),
                    estimatedDurationHours = 1,
                    proposalHandle = 0L,
                )
            val restartRepo =
                mockk<RestartMigrationScheduleRepository>(relaxed = true) {
                    every { find(any(), "retained-origin") } returns ReviewedMigrationSchedule(restartSchedule)
                }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    mode = MigrationMode.AUTOMATIC,
                    restartMigrationScheduleRepository = restartRepo,
                    recoveryId = "retained-origin",
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertEquals(
                1,
                vm.state.value.content
                    ?.transfers
                    ?.size
            )
            coVerify(exactly = 0) { sdk.proposeMigrationTransfers(any()) }
            coVerify(exactly = 1) { restartRepo.find(any(), "retained-origin") }
            collectJob.cancel()
        }

    @Test
    fun automaticModeProposesFreshScheduleWhenNoRestartIsPending() =
        runTest {
            val router = FakeNavigationRouter()
            val freshSchedule =
                MigrationSchedule(
                    transfers =
                        listOf(
                            TransferProposal(
                                id = 200L,
                                amountZatoshi = 100_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 100L,
                                expiryHeight = 200L,
                            ),
                            TransferProposal(
                                id = 201L,
                                amountZatoshi = 200_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 200L,
                                expiryHeight = 300L,
                            ),
                        ),
                    estimatedDurationHours = 2,
                    proposalHandle = 0L,
                )
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { proposeMigrationTransfers(any()) } returns freshSchedule
                }
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    mode = MigrationMode.AUTOMATIC,
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertEquals(
                2,
                vm.state.value.content
                    ?.transfers
                    ?.size
            )
            coVerify(exactly = 1) { sdk.proposeMigrationTransfers(any()) }
            collectJob.cancel()
        }

    // Regression (root cause of the live "No pending migration proposal for this account — call
    // propose/prepare first" crash): on the Zashi in-process signing split path,
    // proposeMigrationTransfersFromSplit() MUST run before submitNoteSplit(). submitNoteSplit()
    // signs the split via the SDK's commit_or_reuse, which clears the in-memory migration-plan
    // cache the handle identifies — so deriving the from-split schedule AFTER submitting throws,
    // because the plan the handle points at is already gone. Mirrors MigrationKeystoneSignVM, which
    // likewise derives the from-split schedule before its first commit.
    @Test
    fun automaticConfirmWithNoteSplitDerivesScheduleFromSplitBeforeSubmittingIt() =
        runTest {
            val approvedOwner = spendable<ZodlAccount>()
            val usk = mockk<UnifiedSpendingKey>()
            val router = FakeNavigationRouter("scheduled-review")
            val splitProposal =
                NoteSplitProposal(
                    outputNotes = listOf(100_000L),
                    fee = 1_000L,
                    proposalHandle = 42L,
                )
            val scheduleFromSplit =
                MigrationSchedule(
                    transfers =
                        listOf(
                            TransferProposal(
                                id = 300L,
                                amountZatoshi = 100_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 100L,
                                expiryHeight = 200L,
                            )
                        ),
                    estimatedDurationHours = 1,
                    proposalHandle = 42L,
                )
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
                    coEvery { isNoteSplitNeeded() } returns true
                    coEvery { prepareNoteSplit() } returns splitProposal
                    coEvery { proposeMigrationTransfersFromSplit(splitProposal) } returns scheduleFromSplit
                    coEvery { submitNoteSplit(splitProposal, usk) } returns
                        TransferResult.Success(TransactionId.new("splittx".toByteArray()))
                }
            val retiredSynchronizer = mockk<Synchronizer>(relaxed = true)
            val activeSynchronizer = mockk<Synchronizer>(relaxed = true) {
                coEvery { restartSyncSession() } returns true
            }
            val provider = mockk<SynchronizerProvider>(relaxed = true) {
                every { synchronizer } returns MutableStateFlow(activeSynchronizer)
                every { isCurrentEngine(activeSynchronizer) } returns true
                coEvery { getSynchronizerOrNull() } returns retiredSynchronizer
            }
            val finalizeMigrationSchedule = FinalizeMigrationScheduleUseCase(
                migrationScheduler = mockk(relaxed = true),
                synchronizerProvider = provider,
                migrationLiveDriver = mockk(relaxed = true),
                migrationTransferStateRepository = mockk(relaxed = true),
            )
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    zashiSpendingKeyDataSource = mockk { coEvery { getZashiSpendingKey() } returns usk },
                    finalizeMigrationSchedule = finalizeMigrationSchedule,
                    mode = MigrationMode.AUTOMATIC,
                    draftTor = false,
                    draftOwner = approvedOwner.sdkAccount.accountUuid.toStorageKeyId(),
                    getSelectedWalletAccount = selectedAccount(approvedOwner),
                    sourceEntryId = "scheduled-review",
                )

            val review = vm.currentReview()
            assertEquals(stringRes(Zatoshi(100_000L)), review.totalAmount)
            coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
            review.onConfirm()
            advanceUntilIdle()

            // Schedule is derived from the split before the split is submitted (the engine's own
            // committed state is the recovery signal — no app-side write-ahead exists anymore).
            coVerifyOrder {
                sdk.proposeMigrationTransfersFromSplit(splitProposal)
                sdk.submitNoteSplit(splitProposal, usk)
            }
            verify(exactly = 0) { retiredSynchronizer.enhanceTransaction(any()) }
            verify(exactly = 0) { activeSynchronizer.enhanceTransaction(any()) }
            coVerify(exactly = 1) { activeSynchronizer.restartSyncSession() }
            val handoff = router.scopedCommands.single()
            assertEquals("scheduled-review", handoff.sourceEntryId)
            val route = assertIs<NavigationCommand.Forward>(handoff.buildCommand()).routes.single()
            assertIs<MigrationScheduledArgs>(route)
            assertTrue(router.forwardedRoutes.isEmpty())
        }

    @Test
    fun rejectsNegativeHandlesBeforeReviewAndRequiresApprovalForAReplacement() = runTest {
        val unusable = schedule(-1L, 400_000L)
        val first = schedule(1L, 100_000L)
        val replacement = schedule(2L, 200_000L)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } returnsMany listOf(unusable, first, replacement)
            coEvery { signAndStoreMigrationSchedule(first, any()) } throws IllegalStateException("StalePlan")
        }
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
        )
        val review = vm.currentReview()
        assertEquals(stringRes(Zatoshi(100_000L)), review.totalAmount)
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }

        review.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(first, any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(replacement, any()) }

        val refreshed = vm.currentReview()
        assertEquals(stringRes(Zatoshi(200_000L)), refreshed.totalAmount)
        review.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        refreshed.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(replacement, any()) }
    }

    @Test
    fun uncertainSplitContinuesTheExactCommittedPlanWithoutAnotherBroadcast() = runTest {
        val approvedOwner = spendable<ZodlAccount>()
        val split = NoteSplitProposal(listOf(100_000L), 1_000L, 42L)
        val expected = schedule(42L, 100_000L)
        val nativeTransfer = mockk<cash.z.ecc.android.sdk.MigrationTransferState> {
            every { isTransfer } returns true
            every { id } returns 42L
            every { amountZatoshi } returns 100_000L
        }
        val state = MigrationState.InProgress(mockk(relaxed = true))
        var committed = false
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } coAnswers {
                if (committed) state else MigrationState.NotStarted
            }
            coEvery { isNoteSplitNeeded() } returns true
            coEvery { prepareNoteSplit() } returns split
            coEvery { proposeMigrationTransfersFromSplit(split) } returns expected
            coEvery { submitNoteSplit(split, any()) } coAnswers {
                committed = true
                TransferResult.NetworkError(retryable = true)
            }
            coEvery { getMigrationTransferStates() } returns
                cash.z.ecc.android.sdk.MigrationTransferStates(listOf(nativeTransfer), 100L)
        }
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            draftTor = false,
            draftOwner = approvedOwner.sdkAccount.accountUuid.toStorageKeyId(),
            getSelectedWalletAccount = selectedAccount(approvedOwner),
            finalizeMigrationSchedule = finalize,
        )

        vm.currentReview().onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.submitNoteSplit(split, any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        coVerify(exactly = 1) { finalize(expected, sdk, any(), false) }
    }

    @Test
    fun committedScheduleRetriesOnlyItsFinalizationAfterASchedulerFailure() = runTest {
        val reviewed = schedule(42L, 100_000L)
        val native = mockk<cash.z.ecc.android.sdk.MigrationTransferState> {
            every { isTransfer } returns true
            every { id } returns 42L
            every { amountZatoshi } returns 100_000L
        }
        var committed = false
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } coAnswers {
                if (committed) MigrationState.InProgress(mockk(relaxed = true)) else MigrationState.NotStarted
            }
            coEvery { proposeMigrationTransfers() } returns reviewed
            coEvery { getMigrationTransferStates() } returns
                cash.z.ecc.android.sdk.MigrationTransferStates(listOf(native), 100L)
            coEvery { signAndStoreMigrationSchedule(reviewed, any()) } coAnswers { committed = true }
        }
        var attempts = 0
        val finalize = mockk<FinalizeMigrationScheduleUseCase> {
            coEvery { this@mockk(reviewed, sdk, any(), false) } coAnswers {
                if (++attempts == 1) error("synthetic scheduler unavailable")
            }
        }
        val router = FakeNavigationRouter("automatic-review")
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            finalizeMigrationSchedule = finalize,
            sourceEntryId = "automatic-review",
        )

        val confirmation = vm.currentReview()
        confirmation.onConfirm()
        advanceUntilIdle()
        assertTrue(router.scopedCommands.isEmpty())
        confirmation.onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(reviewed, any()) }
        coVerify(exactly = 2) { finalize(reviewed, sdk, any(), false) }
        val handoff = router.scopedCommands.single()
        assertEquals("automatic-review", handoff.sourceEntryId)
        assertTrue(handoff.isStillAllowed())
        assertIs<NavigationCommand.Forward>(handoff.buildCommand())
    }

    @Test
    fun automaticConfirmationDoesNotMutateTheWalletAfterItsReviewIsCovered() =
        runTest { assertConfirmationNeedsForeground(ActiveNavigationEntry("scanner", null)) }

    @Test
    fun automaticConfirmationDoesNotMutateTheWalletWhileItsReviewIsBackgrounded() =
        runTest {
            assertConfirmationNeedsForeground(ActiveNavigationEntry("automatic-review", null, hostResumed = false))
        }

    private suspend fun TestScope.assertConfirmationNeedsForeground(afterKeyRequest: ActiveNavigationEntry) {
        val review = "automatic-review"
        val router = FakeNavigationRouter(review)
        val resolvedKey = CompletableDeferred<UnifiedSpendingKey>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } returns schedule(7L, 90_000L)
        }
        val spendingKey = mockk<ZashiSpendingKeyDataSource> {
            coEvery { getZashiSpendingKey() } coAnswers { resolvedKey.await() }
        }
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            zashiSpendingKeyDataSource = spendingKey,
            mode = MigrationMode.AUTOMATIC,
            sourceEntryId = review,
        )
        vm.currentReview().onConfirm()
        runCurrent()
        coVerify(exactly = 1) { spendingKey.getZashiSpendingKey() }
        router.activeEntry.value = afterKeyRequest
        resolvedKey.complete(mockk())
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        assertTrue(router.scopedCommands.isEmpty())
    }

    @Test
    fun storedDirectPreferenceCannotAuthorizeAnUnboundSoftwareSplit() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { isNoteSplitNeeded() } returns true
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
        }
        val tor = mockk<IsMigrationTorEnabledStorageProvider> {
            coEvery { this@mockk.get(any<String>()) } returns false
        }
        val router = FakeNavigationRouter()
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            migrationTorEnabled = tor,
            mode = MigrationMode.AUTOMATIC,
        )

        vm.currentReview().onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.isNoteSplitNeeded() }
        coVerify(exactly = 1) { sdk.prepareNoteSplit() }
        coVerify(exactly = 0) { tor.get(any<String>()) }
        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        assertEquals(emptyList(), router.forwardedRoutes)
    }

    @Test
    fun newTorDraftCannotInheritAFormerDirectPreference() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { isNoteSplitNeeded() } returns true
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
        }
        val tor = mockk<IsMigrationTorEnabledStorageProvider> {
            coEvery { this@mockk.get(any<String>()) } returns false
        }
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = migrationSdk(sdk),
            migrationTorEnabled = tor,
            mode = MigrationMode.AUTOMATIC,
            draftTor = true,
        )

        vm.currentReview().onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.isNoteSplitNeeded() }
        coVerify(exactly = 0) { tor.get(any<String>()) }
        coVerify(exactly = 0) { tor.store(any<String>(), any()) }
        coVerify(exactly = 1) { sdk.prepareNoteSplit() }
    }

    @Test
    fun approvedTorReplacesTheDirectPreferenceForAReusedUnsignedKeystonePlan() = runTest {
        val account = spendable<KeystoneAccount>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        val tor = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true) {
            coEvery { this@mockk.get(any<String>()) } returns false
        }
        val pending = PendingMigrationScheduleRepositoryImpl().apply {
            set(account.sdkAccount.accountUuid.toStorageKeyId(), ReviewedMigrationSchedule(schedule(1L, 200_000L)))
        }
        val vm = vm(
            pendingMigrationScheduleRepository = pending,
            router = FakeNavigationRouter(),
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } returns account
                every { observe() } returns flowOf(account)
            },
            getOrchardMigrationSdk = migrationSdk(sdk),
            migrationTorEnabled = tor,
            mode = MigrationMode.AUTOMATIC,
            draftTor = true,
        )

        vm.currentReview().onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { tor.store(any<String>(), true) }
        coVerify(exactly = 0) { tor.store(any<String>(), false) }
    }

    @Test
    fun immediateConfirmOnAViewOnlyAccountIsRefusedWithoutSigningOrAdopting() =
        runTest {
            val proposal = mockk<Proposal> { coEvery { totalFeeRequired() } returns Zatoshi(1_000L) }
            val router = FakeNavigationRouter()
            val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
            val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
            val submitProposal = mockk<SubmitProposalUseCase>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getSelectedWalletAccount = viewOnlySelected(),
                    getOrchardMigrationSdk = mockk {
                        val sdk = mockk<OrchardMigrationSdk> {
                            coEvery { proposeImmediateMigration() } returns proposal
                        }
                        coEvery { this@mockk(any<String>()) } returns sdk
                        coEvery { fromHydratedAccounts(any<String>()) } returns sdk
                    },
                    zashiProposalRepository = zashiProposalRepository,
                    keystoneProposalRepository = keystoneProposalRepository,
                    submitProposal = submitProposal,
                )

            vm.currentReview().onConfirm()
            advanceUntilIdle()

            assertRefusedAsViewOnly(vm)
            coVerify(exactly = 0) { zashiProposalRepository.setMigrationSweepProposal(any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.setMigrationSweepProposal(any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.createPCZTFromProposal(any()) }
            coVerify(exactly = 0) { submitProposal(any(), any(), any(), any()) }
            assertEquals(emptyList(), router.forwardedRoutes)
        }

    /**
     * The screen proposes its schedule when it opens, so "without proposing" covers the confirm
     * itself: no note split is prepared or submitted and nothing is signed.
     */
    @Test
    fun automaticConfirmOnAViewOnlyAccountIsRefusedWithoutProposing() =
        runTest {
            val router = FakeNavigationRouter()
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
                coEvery { proposeMigrationTransfers() } returns schedule(1L, 200_000L)
            }
            val finalizeMigrationSchedule = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getSelectedWalletAccount = viewOnlySelected(),
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    finalizeMigrationSchedule = finalizeMigrationSchedule,
                    mode = MigrationMode.AUTOMATIC,
                )

            vm.currentReview().onConfirm()
            advanceUntilIdle()

            assertRefusedAsViewOnly(vm)
            coVerify(exactly = 1) { sdk.isNoteSplitNeeded() }
            coVerify(exactly = 0) { sdk.prepareNoteSplit() }
            coVerify(exactly = 0) { sdk.proposeMigrationTransfersFromSplit(any()) }
            coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
            coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
            coVerify(exactly = 0) { finalizeMigrationSchedule(any(), any(), any(), any()) }
            assertEquals(emptyList(), router.forwardedRoutes)
        }

    private fun viewOnlySelected(): GetSelectedWalletAccountUseCase {
        val viewOnly = mockk<ViewOnlyAccount>(relaxed = true) { every { isSpendable } returns false }
        return selectedAccount(viewOnly)
    }

    /** The confirm action ended in the view-only refusal, read from the VM's private confirm LCE. */
    private fun assertRefusedAsViewOnly(vm: MigrationReviewVM) {
        val confirmLce =
            MigrationReviewVM::class.java
                .getDeclaredField("confirmLce")
                .apply { isAccessible = true }
                .get(vm) as MutableLce<*>
        val error = assertNotNull(confirmLce.state.value.error)
        assertEquals(
            AccountOperationUnsupportedException.Kind.VIEW_ONLY,
            assertIs<AccountOperationUnsupportedException>(error.cause).kind
        )
    }

}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewAuthorityTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun confirmedSoftwareSuccessorKeepsThePredecessorBeforeSigning() = runTest {
        val account = spendable<ZodlAccount>()
        val owner = account.sdkAccount.accountUuid.toStorageKeyId()
        val proposal = schedule(42L, 100_000L)
        val recovery = MigrationBroadcastRecovery(MigrationRecoveryTransfer(7, 101, true), "previous", true)
        val storage = migrationRecoveryStorage()
        storage.writeRecovery(owner, recovery)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } returns proposal
            coEvery { signAndStoreMigrationSchedule(proposal, any()) } coAnswers {
                assertEquals(setOf(recovery.transfer), storage.retiredTransfers(owner))
                assertEquals(null, storage.readRecovery(owner))
            }
        }
        val review = vm(
            router = FakeNavigationRouter(),
            getSelectedWalletAccount = selectedAccount(account),
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            migrationDrive = migrationReviewDrive(storage),
        ).currentReview()

        review.onConfirm()
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(proposal, any()) }
        assertEquals(setOf(recovery.transfer), storage.retiredTransfers(owner))
    }

    @Test
    fun freshScheduleWaitsForTheOldTorReminderToBePersisted() = runTest {
        val proposal = schedule(42L, 100_000L)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } returns proposal
        }
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { withIdleDrive<Any>(any()) } coAnswers { firstArg<suspend () -> Any>().invoke() }
            coEvery { withExclusiveAccess<Unit>(any(), any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
            coEvery { clearRetiredPlanReminder(any()) } throws java.io.IOException("Test commit unavailable")
        }
        val review = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            migrationDrive = drive,
        ).currentReview()
        review.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) { drive.clearRetiredPlanReminder(any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
    }

    @Test
    fun automaticConfirmationWaitsForItsReviewAfterAuthenticationAndRetainsAnAdmittedResult() = runTest {
        assertCommittedResult { it.copy(hostResumed = false) }
    }

    @Test
    fun automaticConfirmationRetainsItsResultWhileAnExternalScannerCoversReview() = runTest {
        assertCommittedResult { ActiveNavigationEntry("gift-scanner", null) }
    }

    @Test
    fun automaticConfirmationRecordsCommittedWorkAfterTheReviewIsDisposedWithoutQueueingNavigation() = runTest {
        assertCommittedResult(disposeReview = true) { null }
    }

    private suspend fun TestScope.assertCommittedResult(
        disposeReview: Boolean = false,
        completionEntry: (ActiveNavigationEntry) -> ActiveNavigationEntry?,
    ) {
        val owner = ActiveNavigationEntry("automatic-review", null)
        val router = FakeNavigationRouter(owner.id)
        val signFinished = CompletableDeferred<Unit>()
        val plan = schedule(8L, 100_000L)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } returns plan
            coEvery { signAndStoreMigrationSchedule(plan, any()) } coAnswers { signFinished.await() }
        }
        val authentication = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } coAnswers {
                router.activeEntry.value = owner.copy(hostResumed = false)
            }
        }
        val finalized = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            sourceEntryId = owner.id,
            biometricRepository = authentication,
            finalizeMigrationSchedule = finalized,
        )
        vm.currentReview().onConfirm()
        runCurrent()
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }

        router.activeEntry.value = owner
        runCurrent()
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(plan, any()) }
        router.activeEntry.value = completionEntry(owner)
        if (disposeReview) vm.viewModelScope.cancel()
        signFinished.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { finalized(plan, sdk, any(), false) }
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(plan, any()) }
        coVerify(exactly = 1) { authentication.requestBiometrics(any()) }
        if (disposeReview) {
            assertTrue(router.scopedCommands.isEmpty())
        } else {
            val handoff = router.scopedCommands.single()
            assertEquals(owner.id, handoff.sourceEntryId)
            router.activeEntry.value = owner
            assertTrue(handoff.isStillAllowed())
            assertIs<NavigationCommand.Forward>(handoff.buildCommand())
        }
    }

    @Test
    fun declinedKeystoneNavigationClearsTheExactPreparationBeforeProofsStart() = runTest {
        val sdkProposal = mockk<Proposal> { coEvery { totalFeeRequired() } returns Zatoshi(1_000L) }
        val adopted = MigrationSweepTransactionProposal(sdkProposal)
        val keystone = mockk<KeystoneProposalRepository>(relaxed = true) {
            every { setMigrationSweepProposal(sdkProposal) } returns adopted
            every { transactionProposal } returns MutableStateFlow(adopted)
        }
        val router = FakeNavigationRouter("keystone-review")
        val biometric = mockk<BiometricRepository>(relaxed = true) {
            coEvery { requestBiometrics(any()) } coAnswers {
                router.activeEntry.value = ActiveNavigationEntry("keystone-review", null, hostResumed = false)
            }
        }
        val sdk = mockk<OrchardMigrationSdk> { coEvery { proposeImmediateMigration() } returns sdkProposal }
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            getSelectedWalletAccount = selectedAccount(spendable<KeystoneAccount>()),
            keystoneProposalRepository = keystone,
            sourceEntryId = "keystone-review",
            biometricRepository = biometric,
        )

        vm.currentReview().onConfirm()
        runCurrent()
        assertTrue(router.scopedCommands.isEmpty())
        verify(exactly = 0) { keystone.setMigrationSweepProposal(any()) }
        router.activeEntry.value = ActiveNavigationEntry("keystone-review", null)
        runCurrent()
        val handoff = router.scopedCommands.single()
        assertTrue(handoff.isStillAllowed())
        verify(exactly = 0) { keystone.activateReviewedMigration(any(), any()) }
        handoff.acknowledge(false)
        advanceUntilIdle()

        verify(exactly = 1) { keystone.clear(adopted) }
        verify(exactly = 0) { keystone.activateReviewedMigration(any(), any()) }
    }

    @Test
    fun revokedWalletAuthorityPreservesTheEnteredSplitWithoutNewScheduleSigning() = runTest {
        val approvedOwner = spendable<ZodlAccount>()
        val split = NoteSplitProposal(listOf(100_000L), 1_000L, 42L)
        val reviewed = schedule(42L, 100_000L)
        val returned = CompletableDeferred<TransferResult>()
        var committed = false
        val savedTransfer = mockk<cash.z.ecc.android.sdk.MigrationTransferState> {
            every { isTransfer } returns true
            every { id } returns 42L
            every { amountZatoshi } returns 100_000L
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } coAnswers {
                if (committed) MigrationState.InProgress(mockk(relaxed = true)) else MigrationState.NotStarted
            }
            coEvery { isNoteSplitNeeded() } returns true
            coEvery { prepareNoteSplit() } returns split
            coEvery { proposeMigrationTransfersFromSplit(split) } returns reviewed
            coEvery { submitNoteSplit(split, any()) } coAnswers { returned.await().also { committed = true } }
            coEvery { getMigrationTransferStates() } returns
                cash.z.ecc.android.sdk.MigrationTransferStates(listOf(savedTransfer), 100L)
        }
        var authorityCurrent = true
        val authority = mockk<WalletActionAccess> {
            coEvery { this@mockk.capture(any<WalletAccount>()) } answers { { authorityCurrent } }
        }
        val router = FakeNavigationRouter("automatic-split")
        val finalize = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            draftTor = false,
            draftOwner = approvedOwner.sdkAccount.accountUuid.toStorageKeyId(),
            getSelectedWalletAccount = selectedAccount(approvedOwner),
            sourceEntryId = "automatic-split",
            walletActionAccess = authority,
            finalizeMigrationSchedule = finalize,
        )

        vm.currentReview().onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.submitNoteSplit(split, any()) }
        authorityCurrent = false
        returned.complete(TransferResult.Success(TransactionId.new("isolated-split".toByteArray())))
        advanceUntilIdle()

        coVerify(exactly = 1) { sdk.submitNoteSplit(split, any()) }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        coVerify(exactly = 1) { finalize(reviewed, sdk, any(), false) }
        assertTrue(router.scopedCommands.isEmpty())
    }
}


@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewNavigationTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun stalePlanRefreshKeepsTheOriginalBackActionAvailable() = runTest {
        val owner = "stale-migration-review"
        val router = FakeNavigationRouter(owner)
        val first = schedule(1L, 100_000L)
        val replacement = CompletableDeferred<MigrationSchedule>()
        var proposals = 0
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { proposeMigrationTransfers() } coAnswers {
                if (++proposals == 1) first else replacement.await()
            }
            coEvery { signAndStoreMigrationSchedule(first, any()) } throws IllegalStateException("StalePlan")
        }
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = migrationSdk(sdk),
            mode = MigrationMode.AUTOMATIC,
            sourceEntryId = owner,
        )
        try {
            val review = vm.currentReview()
            review.onConfirm()
            runCurrent()
            assertEquals(2, proposals)
            assertTrue(router.scopedCommands.isEmpty())

            review.onBack()
            val dismissal = router.scopedCommands.single()
            assertEquals(owner, dismissal.sourceEntryId)
            assertEquals(NavigationCommand.Back, dismissal.buildCommand())
            coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
            replacement.cancel()
        }
    }
}

private suspend fun MigrationReviewVM.currentReview() =
    requireNotNull(state.first { state -> !state.isLoading && state.content != null }.content)

private fun schedule(handle: Long, amount: Long) = MigrationSchedule(
    transfers = listOf(TransferProposal(
        id = handle, amountZatoshi = amount, anchorHeight = 10L,
        nextExecutableAfterHeight = 20L, expiryHeight = 30L,
    )),
    estimatedDurationHours = 1,
    proposalHandle = handle,
)

private fun vm(
    router: NavigationRouter,
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase = selectedAccount(spendable<ZodlAccount>()),
    zashiSpendingKeyDataSource: ZashiSpendingKeyDataSource =
        mockk {
            coEvery { getZashiSpendingKey() } returns mockk<UnifiedSpendingKey>()
        },
    getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true),
    keystoneProposalRepository: KeystoneProposalRepository = mockk(relaxed = true),
    zashiProposalRepository: ZashiProposalRepository = mockk(relaxed = true),
    submitProposal: SubmitProposalUseCase = mockk(relaxed = true),
    finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase = mockk(relaxed = true),
    migrationTorEnabled: IsMigrationTorEnabledStorageProvider = mockk(relaxed = true),
    mode: MigrationMode = MigrationMode.IMMEDIATE,
    pendingMigrationScheduleRepository: PendingMigrationScheduleRepository =
        PendingMigrationScheduleRepositoryImpl(),
    draftTor: Boolean? = null,
    draftOwner: String? = null,
    recoveryId: String? = null,
    restartMigrationScheduleRepository: RestartMigrationScheduleRepository =
        mockk<RestartMigrationScheduleRepository>(relaxed = true) { every { find(any(), any()) } returns null },
    sourceEntryId: String? = null,
    walletActionAccess: WalletActionAccess = mockk {
        coEvery { capture(any<WalletAccount>()) } returns { true }
    },
    biometricRepository: BiometricRepository = mockk(relaxed = true),
    migrationDrive: MigrationDriveOnce = mockk {
        every { permitsForeground(any()) } returns true
        coEvery { withIdleDrive<Any>(any()) } coAnswers { firstArg<suspend () -> Any>().invoke() }
        coEvery { clearRetiredPlanReminder(any()) } returns Unit
        coEvery { withExclusiveAccess<Unit>(any(), any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
    },
) = MigrationReviewVM(
    args = MigrationReviewArgs(mode = mode, accountKeyId = draftOwner, useTor = draftTor, recoveryId = recoveryId),
    getOrchardMigrationSdk = getOrchardMigrationSdk,
    pendingMigrationScheduleRepository = pendingMigrationScheduleRepository,
    pendingKeystone = mockk { every { peek(any()) } returns null },
    restartMigrationScheduleRepository = restartMigrationScheduleRepository,
    finalizeMigrationSchedule = finalizeMigrationSchedule,
    migrationTorEnabled = migrationTorEnabled,
    navigationRouter = router,
    exchangeRateRepository =
        mockk<ExchangeRateRepository>(relaxed = true) {
            every { state } returns MutableStateFlow(ExchangeRateState.OptedOut)
        },
    getSelectedWalletAccount = getSelectedWalletAccount,
    errorStateMapper = mockk<ErrorMapperUseCase>(relaxed = true),
    zashiSpendingKeyDataSource = zashiSpendingKeyDataSource,
    biometricRepository = biometricRepository,
    zashiProposalRepository = zashiProposalRepository,
    keystoneProposalRepository = keystoneProposalRepository,
    submitProposal = submitProposal,
    sourceEntryId = sourceEntryId,
    walletActionAccess = walletActionAccess,
    migrationDrive = migrationDrive,
    submissionTransport = fixtureSubmissionTransport { getOrchardMigrationSdk(it) },
)

private class FakeNavigationRouter(entryId: String? = null) : NavigationRouter {
    override val activeEntry = MutableStateFlow(entryId?.let { ActiveNavigationEntry(it, null) })
    val forwardedRoutes = mutableListOf<Any>()
    val scopedCommands = mutableListOf<NavigationCommand.ForEntry>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) = Unit

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() = Unit

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
        val current = activeEntry.value?.let { entry -> mockk<NavBackStackEntry> { every { id } returns entry.id } }
        (block(current) as? NavigationCommand.ForEntry)?.let(scopedCommands::add)
    }

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}

private inline fun <reified T : WalletAccount> spendable(): T =
    mockk<T>(relaxed = true) { every { isSpendable } returns true }

private fun selectedAccount(account: WalletAccount): GetSelectedWalletAccountUseCase = mockk {
    coEvery { this@mockk() } returns account
    every { observe() } returns flowOf(account)
}

private fun migrationSdk(sdk: OrchardMigrationSdk): GetOrchardMigrationSdkUseCase = mockk {
    coEvery { this@mockk(any<String>()) } returns sdk
    coEvery { fromHydratedAccounts(any<String>()) } returns sdk
}
