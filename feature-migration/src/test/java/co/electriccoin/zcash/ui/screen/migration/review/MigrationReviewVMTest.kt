package co.electriccoin.zcash.ui.screen.migration.review

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.PreparationStep
import cash.z.ecc.android.sdk.MigrationProgress
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.NoteSplitProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.common.LceErrorRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
abstract class MigrationReviewTestScope {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewRecoveryTest : MigrationReviewTestScope() {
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
                    every { consume("reviewed-account", "recovery") } returns restartSchedule
                }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    mode = MigrationMode.AUTOMATIC,
                    restartId = "recovery",
                    restartMigrationScheduleRepository = restartRepo,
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
            coVerify(exactly = 1) { restartRepo.consume("reviewed-account", "recovery") }
            vm.navigateBack()
            advanceUntilIdle()
            assertEquals(1, router.homeCount)
            assertEquals(0, router.backCount)
            collectJob.cancel()
        }

    @Test
    fun automaticModeProposesFreshScheduleWhenNoRestartIsPending() = checkFreshPlan(false)

    @Test
    fun abandonedRecoveryCannotSupplyANewSetupForTheSameAccount() = checkFreshPlan(true)

    @Test
    fun missingRecoveryNeverSubstitutesANewProposal() = runTest {
        val router = FakeNavigationRouter()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val vm = vm(
            router = router,
            mode = MigrationMode.AUTOMATIC,
            mapper = ErrorMapperUseCase(mockk(), mockk()),
            restartId = "gone",
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            restartMigrationScheduleRepository = RestartMigrationScheduleRepositoryImpl(WalletWriteAccess()),
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        kotlin.test.assertNull(vm.state.value.content)
        coVerify(exactly = 1) { sdk.getMigrationStateUnreconciled() }
        val sheet = assertIs<LceError.BottomSheet>(vm.state.value.error).state
        sheet.primaryAction.onClick()
        advanceUntilIdle()
        assertEquals(stringRes(DesignR.string.migrationReview_lostMessage), sheet.message)
        assertEquals(stringRes(DesignR.string.migrationReview_home), sheet.primaryAction.text)
        kotlin.test.assertNull(sheet.secondaryAction)
        assertEquals(1, router.homeCount)
        coVerify(exactly = 0) { sdk.proposeMigrationTransfers(any()) }
        observer.cancel()
    }

    private fun checkFreshPlan(abandoned: Boolean) =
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
            val repo = RestartMigrationScheduleRepositoryImpl(WalletWriteAccess())
            if (abandoned) {
                val prior = MigrationSchedule(
                    transfers = freshSchedule.transfers.take(1),
                    estimatedDurationHours = 1,
                    proposalHandle = 1L,
                )
                repo.set("reviewed-account", prior)
            }
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    restartMigrationScheduleRepository = repo,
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
}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewVMTest : MigrationReviewTestScope() {
    @Test
    fun restoredReviewWithoutTorChoiceReturnsBeforeProposing() = runTest {
        for (mode in listOf(MigrationMode.IMMEDIATE, MigrationMode.AUTOMATIC)) {
            verifyMissingRoute(mode)
        }
    }

    private suspend fun TestScope.verifyMissingRoute(mode: MigrationMode) {
        val router = FakeNavigationRouter()
        val rates = MutableStateFlow<ExchangeRateState>(ExchangeRateState.OptedOut)
        val lookup = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = lookup,
            rates = rates,
            mode = mode,
            useTor = null,
            mapper = ErrorMapperUseCase(mockk(), mockk()),
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertEquals(null, vm.state.value.content)
        val sheet = assertIs<LceError.BottomSheet>(vm.state.value.error).state
        assertEquals(stringRes(DesignR.string.migrationReview_reviewAgain), sheet.message)
        assertEquals(stringRes(DesignR.string.general_back), sheet.primaryAction.text)
        rates.value = ExchangeRateState.OptIn
        advanceUntilIdle()
        kotlin.test.assertSame(sheet, assertIs<LceError.BottomSheet>(vm.state.value.error).state)
        sheet.primaryAction.onClick()
        advanceUntilIdle()
        assertEquals(1, router.backCount)
        coVerify(exactly = 0) { lookup() }
        collection.cancel()
    }

    @Test
    fun dismissingAFailedProposalLeavesReviewButAnOldDismissCannotExitAfterRetry() = runTest {
        val router = FakeNavigationRouter()
        val lookup = mockk<GetOrchardMigrationSdkUseCase>()
        coEvery { lookup() } throws IllegalStateException("Offline")
        val review = vm(
            router = router,
            getOrchardMigrationSdk = lookup,
            mapper = ErrorMapperUseCase(mockk(), mockk()),
        )
        val collect = launch { review.state.collect {} }
        advanceUntilIdle()
        val first = assertIs<LceError.BottomSheet>(review.state.value.error).state
        first.primaryAction.onClick()
        advanceUntilIdle()
        coVerify(exactly = 2) { lookup() }
        first.onBack()
        advanceUntilIdle()
        assertEquals(0, router.backCount)
        val second = assertIs<LceError.BottomSheet>(review.state.value.error).state
        second.onBack()
        advanceUntilIdle()
        assertEquals(1, router.backCount)
        collect.cancel()
    }

    @Test
    fun softwareSweepUsesTheProposalFromTheDisplayedReview() = runTest {
        verifyReviewedSweep(spendable<ZodlAccount>(), useTor = true)
    }

    @Test
    fun keystoneSweepUsesTheProposalFromTheDisplayedReview() = runTest {
        verifyReviewedSweep(spendable<KeystoneAccount>(), useTor = true)
        verifyReviewedSweep(spendable<KeystoneAccount>(), useTor = false)
    }

    private suspend fun TestScope.verifyReviewedSweep(account: WalletAccount, useTor: Boolean) {
        val proposal = sweepFixture()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { proposeImmediateMigration(TransactionPool.ORCHARD, TransactionPool.IRONWOOD, useTor) } returns
                proposal
        }
        val submit = mockk<SubmitProposalUseCase>(relaxed = true)
        val vm = vm(
            router = FakeNavigationRouter(),
            ownerAccount = account,
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } returns account
                every { observe() } returns flowOf(account)
            },
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            submitProposal = submit,
            useTor = useTor,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        val review = assertNotNull(vm.state.value.content)
        assertEquals(account is KeystoneAccount, review.isKeystone)
        assertEquals(useTor, review.requireTor)
        review.onConfirm()
        advanceUntilIdle()
        val active = io.mockk.slot<() -> Boolean>()
        val owner = io.mockk.slot<() -> Boolean>()
        coVerify(exactly = 1) {
            submit.submitMigrationSweep(
                refEq(proposal), Zatoshi(499_000L), refEq(account), "migration-review", capture(active), capture(owner)
            )
        }
        assertTrue(active.captured())
        vm.endVisit()
        assertEquals(false, active.captured())
        assertTrue(owner.captured())
        collection.cancel()
    }

    // Submitting a split consumes the SDK plan handle. Review its schedule before submission.
    @Test
    fun automaticConfirmUsesReviewedSplitOnceEvenAfterExpiry() = runTest {
        verifySplit(TransferResult.Success(TransactionId.new("splittx".toByteArray())))
        verifySplit(TransferResult.Expired)
        verifySplit(TransferResult.NetworkError(retryable = false))
        verifySplit(TransferResult.NetworkError(retryable = true))
    }

    private suspend fun TestScope.verifySplit(result: TransferResult) {
        val usk = mockk<UnifiedSpendingKey>()
        val router = FakeNavigationRouter()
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
                coEvery { getMigrationState() } returns MigrationState.NotStarted
                coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
                coEvery { isNoteSplitNeeded() } returns true
                coEvery { prepareNoteSplit() } returns splitProposal
                coEvery { proposeMigrationTransfersFromSplit(splitProposal) } returns scheduleFromSplit
                coEvery { submitNoteSplit(splitProposal, usk) } returns result
            }
        val finalizeMigrationSchedule = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        val vm =
            vm(
                router = router,
                getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                zashiSpendingKeyDataSource = mockk { coEvery { getZashiSpendingKey() } returns usk },
                finalizeMigrationSchedule = finalizeMigrationSchedule,
                mode = MigrationMode.AUTOMATIC,
            )

        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        val displayed = assertNotNull(vm.state.value.content)
        assertEquals(1, displayed.transfers.size)
        coVerify(exactly = 0) { sdk.proposeMigrationTransfers(any()) }
        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
        displayed.onConfirm()
        advanceUntilIdle()
        if (result is TransferResult.Success) {
            coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(refEq(scheduleFromSplit), usk) }
        } else {
            val failure = assertNotNull(vm.state.value.content?.failureSheet)
            assertEquals(null, failure.onRetry)
            assertEquals(result is TransferResult.NetworkError, failure.checkActivity != null)
            displayed.onConfirm()
            advanceUntilIdle()
            if (result is TransferResult.NetworkError) {
                val open = assertNotNull(failure.checkActivity)
                open()
                open()
                advanceUntilIdle()
                assertEquals(listOf<Any>(ActivityHistoryArgs), router.replacements)
            }
            coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        }
        coVerify(exactly = 1) { sdk.submitNoteSplit(any(), any()) }
        collection.cancel()

        // Schedule is derived from the split before the split is submitted (the engine's own
        // committed state is the recovery signal — no app-side write-ahead exists anymore).
        coVerifyOrder {
            sdk.proposeMigrationTransfersFromSplit(splitProposal)
            sdk.submitNoteSplit(splitProposal, usk)
        }
    }

    @Test
    fun immediateConfirmOnAViewOnlyAccountIsRefusedWithoutSigningOrAdopting() =
        runTest {
            val router = FakeNavigationRouter()
            val submitProposal = mockk<SubmitProposalUseCase>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getSelectedWalletAccount = viewOnlySelected(),
                    submitProposal = submitProposal,
                )

            advanceUntilIdle()

            assertRefusedAsViewOnly(vm, "proposeLce")
            coVerify(exactly = 0) { submitProposal.submitMigrationSweep(any(), any(), any(), any(), any(), any()) }
            assertEquals(emptyList(), router.forwardedRoutes)
        }

    /**
     * The screen proposes its schedule when it opens, so "without proposing" covers the confirm
     * itself: no note split is prepared or submitted and nothing is signed.
     */
    @Test
    fun automaticReviewOnAViewOnlyAccountIsRefusedWithoutProposing() =
        runTest {
            val router = FakeNavigationRouter()
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            val finalizeMigrationSchedule = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getSelectedWalletAccount = viewOnlySelected(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    finalizeMigrationSchedule = finalizeMigrationSchedule,
                    mode = MigrationMode.AUTOMATIC,
                )

            advanceUntilIdle()

            assertRefusedAsViewOnly(vm, "proposeLce")
            coVerify(exactly = 0) { sdk.isNoteSplitNeeded() }
            coVerify(exactly = 0) { sdk.prepareNoteSplit() }
            coVerify(exactly = 0) { sdk.proposeMigrationTransfersFromSplit(any()) }
            coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
            coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
            coVerify(exactly = 0) {
                finalizeMigrationSchedule.finalizeCommittedSchedule(any(), any(), any(), any(), any())
            }
            assertEquals(emptyList(), router.forwardedRoutes)
        }

    private fun viewOnlySelected(): GetSelectedWalletAccountUseCase {
        val viewOnly = mockk<ViewOnlyAccount>(relaxed = true) { every { isSpendable } returns false }
        return mockk {
            coEvery { this@mockk() } returns viewOnly
            every { observe() } returns flowOf(viewOnly)
        }
    }

    /** Reads the action's refusal before the flow maps it to presentation text. */
    private fun assertRefusedAsViewOnly(vm: MigrationReviewVM, field: String = "confirmLce") {
        val confirmLce =
            MigrationReviewVM::class.java
                .getDeclaredField(field)
                .apply { isAccessible = true }
                .get(vm) as MutableLce<*>
        val error = assertNotNull(confirmLce.state.value.error)
        assertEquals(
            AccountOperationUnsupportedException.Kind.VIEW_ONLY,
            assertIs<AccountOperationUnsupportedException>(error.cause).kind
        )
    }

    @Test
    fun torSelectionBlocksDirectNoteSplit() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { isNoteSplitNeeded() } returns true
        }
        val tor = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true) {
            coEvery { this@mockk.get("reviewed-account") } returns true
        }
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            mode = MigrationMode.AUTOMATIC,
            useTor = true,
            tor = tor,
        )
        advanceUntilIdle()
        invokeOnConfirmAutomatic(vm, mockk(relaxed = true))
        advanceUntilIdle()
        coVerifyOrder {
            tor.store("reviewed-account", true)
            tor.get("reviewed-account")
            sdk.isNoteSplitNeeded()
        }
        coVerify(exactly = 0) { sdk.prepareNoteSplit() }
        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
    }

    @Test
    fun retryAfterCommitOnlyFinishesTheOriginalPlan() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
            coEvery { isNoteSplitNeeded() } returns false
        }
        val tor = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true) {
            coEvery { this@mockk.get("reviewed-account") } returns false
        }
        val finish = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
        var attempts = 0
        coEvery {
            finish.finalizeCommittedSchedule(any(), any(), any(), any(), any())
        } coAnswers {
            attempts++
            check(attempts > 1) { "Engine restarted" }
        }
        val router = FakeNavigationRouter()
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            mode = MigrationMode.AUTOMATIC,
            tor = tor,
            finalizeMigrationSchedule = finish,
        )
        val schedule = mockk<MigrationSchedule>(relaxed = true)
        advanceUntilIdle()
        invokeOnConfirmAutomatic(vm, schedule)
        advanceUntilIdle()
        assertEquals(1, attempts)
        coEvery { sdk.getMigrationStateUnreconciled() } returns mockk<MigrationState.InProgress>()
        invokeOnConfirmAutomatic(vm, schedule)
        advanceUntilIdle()
        vm.endVisit()
        vm.beginVisit()
        invokeOnConfirmAutomatic(vm, schedule)
        advanceUntilIdle()
        assertEquals(2, attempts)
        coVerify(exactly = 1) { tor.store("reviewed-account", false) }
        coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(schedule, any()) }
    }

    @Test
    fun delayedTorWriteMustSucceedBeforePreparingTheSchedule() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val tor = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true) {
            coEvery { store("reviewed-account", true) } coAnswers { gate.await() }
            coEvery { this@mockk.get("reviewed-account") } returns false
        }
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            mode = MigrationMode.AUTOMATIC,
            useTor = true,
            tor = tor,
        )
        advanceUntilIdle()
        invokeOnConfirmAutomatic(vm, mockk(relaxed = true))
        advanceUntilIdle()
        coVerify(exactly = 1) { tor.store("reviewed-account", true) }
        coVerify(exactly = 0) { sdk.isNoteSplitNeeded() }
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { tor.get("reviewed-account") }
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
    }

    @Test
    fun missedExitAllowsFreshBackWithoutRevivingAnApproval() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val tor = mockk<IsMigrationTorEnabledStorageProvider> {
            coEvery { store("reviewed-account", true) } coAnswers { gate.await() }
            coEvery { this@mockk.get("reviewed-account") } returns true
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter().apply { busy = true }
        val vm = vm(
            router = router,
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            mode = MigrationMode.AUTOMATIC,
            useTor = true,
            tor = tor,
        )
        advanceUntilIdle()
        invokeOnConfirmAutomatic(vm, mockk(relaxed = true))
        advanceUntilIdle()
        coVerify(exactly = 1) { tor.store("reviewed-account", true) }
        vm.navigateBack()
        advanceUntilIdle()
        assertEquals(null, checkNotNull(router.delayed).invoke())
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
        assertTrue(router.forwardedRoutes.isEmpty())
        router.busy = false
        vm.navigateBack()
        vm.navigateBack()
        advanceUntilIdle()
        assertEquals(1, router.backCount)
    }

    @Test
    fun leavingOrLockingDuringRouteStoragePreventsFreshSigning() = runTest {
        for (back in listOf(true, false)) {
            var unlocked = true
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val tor = mockk<IsMigrationTorEnabledStorageProvider> {
                coEvery { store("reviewed-account", true) } coAnswers { gate.await() }
                coEvery { this@mockk.get("reviewed-account") } returns true
            }
            val router = FakeNavigationRouter()
            val vm = vm(
                router = router,
                getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                mode = MigrationMode.AUTOMATIC,
                useTor = true,
                tor = tor,
                unlocked = { unlocked },
            )
            advanceUntilIdle()
            val plan = mockk<MigrationSchedule>(relaxed = true)
            invokeOnConfirmAutomatic(vm, plan)
            advanceUntilIdle()
            invokeOnConfirmAutomatic(vm, plan)
            advanceUntilIdle()
            coVerify(exactly = 1) { tor.store("reviewed-account", true) }
            if (back) vm.navigateBack() else unlocked = false
            gate.complete(Unit)
            advanceUntilIdle()
            coVerify(exactly = 0) { sdk.isNoteSplitNeeded() }
            coVerify(exactly = 0) { sdk.signAndStoreMigrationSchedule(any(), any()) }
            assertTrue(router.forwardedRoutes.isEmpty())
        }
    }

    @Test
    fun changedAccountCannotInheritDirectConsent() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            mode = MigrationMode.AUTOMATIC,
            reviewOwner = "other-account",
        )
        advanceUntilIdle()
        invokeOnConfirmAutomatic(vm, mockk(relaxed = true))
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.proposeMigrationTransfers() }
        coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }
    }

    @Test
    fun reviewClearsWhenSelectionIsLostOrReplaced() = runTest {
        for (mode in listOf(MigrationMode.IMMEDIATE, MigrationMode.AUTOMATIC)) {
            val account = spendable<ZodlAccount>()
            val selected = MutableStateFlow<WalletAccount?>(account)
            val proposal = sweepFixture()
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery {
                    proposeImmediateMigration(TransactionPool.ORCHARD, TransactionPool.IRONWOOD, false)
                } returns proposal
                coEvery { proposeMigrationTransfers(any()) } returns
                    MigrationSchedule(
                        transfers = listOf(
                            TransferProposal(
                                id = 100L,
                                amountZatoshi = 500_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 100L,
                                expiryHeight = 200L,
                            )
                        ),
                        estimatedDurationHours = 1,
                        proposalHandle = 0L,
                    )
            }
            val vm = vm(
                router = FakeNavigationRouter(),
                ownerAccount = account,
                stillSelected = { selected.value === account },
                getSelectedWalletAccount = mockk {
                    coEvery { this@mockk() } returns account
                    every { observe() } returns selected
                },
                getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                mode = mode,
            )
            val collection = launch { vm.state.collect {} }
            advanceUntilIdle()
            assertNotNull(vm.state.value.content)
            selected.value = if (mode == MigrationMode.IMMEDIATE) null else spendable<KeystoneAccount>()
            advanceUntilIdle()
            assertEquals(null, vm.state.value.content)
            assertNotNull(vm.state.value.error)
            collection.cancel()
        }
    }

    @Test
    fun expiredScheduleCannotBeReplacedOrRetriedWithoutAnotherReview() = runTest {
        for (reason in listOf("StalePlan", "BoundaryCheckpointMissing")) {
            val schedule = mockk<MigrationSchedule>(relaxed = true)
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
                coEvery { isNoteSplitNeeded() } returns false
                coEvery { signAndStoreMigrationSchedule(any(), any()) } throws IllegalStateException(reason)
            }
            val vm = vm(
                router = FakeNavigationRouter(),
                getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                mode = MigrationMode.AUTOMATIC,
                restartId = "recovery",
                restartMigrationScheduleRepository = mockk { every { consume(any(), "recovery") } returns schedule },
            )
            advanceUntilIdle()
            repeat(2) {
                invokeOnConfirmAutomatic(vm, schedule)
                advanceUntilIdle()
            }
            coVerify(exactly = 1) { sdk.signAndStoreMigrationSchedule(any(), any()) }
            coVerify(exactly = 0) { sdk.proposeMigrationTransfers(any()) }
        }
    }

    @Test
    fun onlyTheSameKeystonePlanAndRouteCanResume() = runTest {
        verifyRecovery(storedTor = false, changeAmount = false, expectedRoutes = 1)
        verifyRecovery(storedTor = false, changeAmount = false, expectedRoutes = 1, fresh = true)
        verifyRecovery(storedTor = false, changeAmount = false, expectedRoutes = 1, signingDelay = true)
        verifyRecovery(storedTor = false, changeAmount = false, expectedRoutes = 1, complete = true)
        verifyRecovery(storedTor = true, changeAmount = false, expectedRoutes = 0)
        verifyRecovery(storedTor = false, changeAmount = true, expectedRoutes = 0)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.verifyRecovery(
    storedTor: Boolean,
    changeAmount: Boolean,
    expectedRoutes: Int,
    complete: Boolean = false,
    fresh: Boolean = false,
    signingDelay: Boolean = false,
) {
    val router = FakeNavigationRouter()
    val account = spendable<KeystoneAccount>()
    val schedule = MigrationSchedule(
        transfers = listOf(
            TransferProposal(
                id = 1L,
                amountZatoshi = 100_000L,
                anchorHeight = 10L,
                nextExecutableAfterHeight = 100L,
                expiryHeight = 200L,
            ),
        ),
        preparations = listOf(
            PreparationStep(id = 0L, layer = 0, index = 0, broadcastHeight = 10L, dependsOn = emptyList())
        ),
        estimatedDurationHours = 1,
        proposalHandle = 42L,
    )
    val pending = PendingMigrationScheduleRepositoryImpl().apply { set("reviewed-account", schedule) }
    val rounds = if (fresh) PendingKeystoneMigrationPcztsRepositoryImpl() else retainedRounds(complete)
    val tor = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true) {
        coEvery { this@mockk.get("reviewed-account") } returns storedTor
    }
    var amount = 100_000L
    val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
        coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(
            MigrationProgress(completedTransfers = 0, totalTransfers = 1, nextTransferReadyAtHeight = null)
        )
        coEvery { getMigrationTransferStates() } coAnswers {
            val row = MigrationTransferState(
                id = 1L, isTransfer = true, isSent = false, isProved = false, scheduledHeight = 100L,
                anchorBoundaryHeight = 10L, amountZatoshi = amount, expiryHeight = 200L,
            )
            val split = MigrationTransferState(
                id = 0L, isTransfer = false, isSent = false, isProved = false, scheduledHeight = 10L,
                anchorBoundaryHeight = null, prepLayer = 0, prepIndex = 0, dependsOn = emptyList(),
            )
            MigrationTransferStates(transfers = listOf(row, split), tipHeight = if (complete) 101L else 50L)
        }
        coEvery { estimatedChainTip() } returns when {
            complete -> -1L
            signingDelay -> 50L
            else -> 101L
        }
        coEvery { estimatedSecondsPerBlock() } returns 75L
    }
    if (fresh) {
        pending.clear()
        coEvery { sdk.getMigrationStateUnreconciled() } returns MigrationState.NotStarted
        coEvery { sdk.proposeMigrationTransfers(any()) } returns schedule
    }
    val vm = vm(
        router, ownerAccount = account, mode = MigrationMode.AUTOMATIC, tor = tor,
        pending = pending, rounds = rounds,
        getSelectedWalletAccount = mockk {
            coEvery { this@mockk() } returns account
            every { observe() } returns flowOf(account)
        },
        getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
    )
    val collection = launch { vm.state.collect {} }
    advanceUntilIdle()
    if (storedTor) {
        assertEquals(null, vm.state.value.content)
        assertNotNull(vm.state.value.error)
    } else {
        if (changeAmount) amount++
        val review = assertNotNull(vm.state.value.content)
        assertEquals(complete, review.alreadySigned)
        if (signingDelay) {
            assertEquals(stringRes(formatMigrationDuration(50L * 75L)), review.estimatedDuration)
            coEvery { sdk.estimatedChainTip() } returns 101L
        } else {
            assertEquals(stringRes(DesignR.string.migrationTimeline_ready), review.transfers.single().scheduledLabel)
            assertEquals(stringRes(formatMigrationDuration(0L)), review.estimatedDuration)
        }
        review.onConfirm()
        advanceUntilIdle()
    }
    assertEquals(expectedRoutes, router.forwardedRoutes.size)
    if (expectedRoutes == 1) {
        val destination = router.forwardedRoutes.single()
        if (complete) {
            assertEquals(MigrationScheduledArgs, destination)
        } else {
            assertTrue(destination is MigrationKeystoneSignArgs)
            verifyReturningRound(vm, schedule, rounds, router)
        }
    }
    val proposals = if (fresh) 1 else 0
    coVerify(exactly = proposals) { tor.store(any(), any()) }
    coVerify(exactly = proposals) { sdk.proposeMigrationTransfers(any()) }
    collection.cancel()
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.verifyReturningRound(
    vm: MigrationReviewVM,
    schedule: MigrationSchedule,
    rounds: PendingKeystoneMigrationPcztsRepository,
    router: FakeNavigationRouter,
) {
    val key = "reviewed-account"
    val returned = assertNotNull(retainedRounds(false).get(key))
    returned.returnedPlan = schedule
    vm.endVisit()
    rounds.set(key, returned)
    vm.beginVisit()
    advanceUntilIdle()
    val resumed = assertNotNull(vm.state.value.content)
    assertEquals(stringRes(formatMigrationDuration(0L)), resumed.estimatedDuration)
    assertEquals(stringRes(DesignR.string.migrationTimeline_ready), resumed.transfers.single().scheduledLabel)
    resumed.onConfirm()
    advanceUntilIdle()
    assertEquals(2, router.forwardedRoutes.size)
    assertTrue(rounds.get(key) === returned)

    vm.endVisit()
    rounds.set(key, returned.copy())
    vm.beginVisit()
    advanceUntilIdle()
    assertNotNull(vm.state.value.content).onConfirm()
    advanceUntilIdle()
    assertEquals(2, router.forwardedRoutes.size)
}

private fun invokeOnConfirmAutomatic(vm: MigrationReviewVM, sched: MigrationSchedule) {
    val method =
        MigrationReviewVM::class.java.getDeclaredMethod("onConfirmAutomatic", MigrationSchedule::class.java)
    method.isAccessible = true
    method.invoke(vm, sched)
}

private fun vm(
    router: NavigationRouter,
    selection: () -> MigrationWriteOwner = { MigrationWriteOwner("reviewed-account", 0, 0) },
    rates: MutableStateFlow<ExchangeRateState> = MutableStateFlow(ExchangeRateState.OptedOut),
    ownerAccount: WalletAccount = spendable<ZodlAccount>(),
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase =
        mockk {
            coEvery { this@mockk() } returns spendable<ZodlAccount>()
            every { observe() } returns flowOf(spendable<ZodlAccount>())
        },
    zashiSpendingKeyDataSource: ZashiSpendingKeyDataSource =
        mockk {
            coEvery { getZashiSpendingKey() } returns mockk<UnifiedSpendingKey>()
        },
    getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true),
    submitProposal: SubmitProposalUseCase = mockk(relaxed = true),
    finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase = mockk(relaxed = true),
    mode: MigrationMode = MigrationMode.IMMEDIATE,
    useTor: Boolean? = false,
    mapper: ErrorMapperUseCase = mockk(relaxed = true),
    reviewOwner: String = "reviewed-account",
    restartId: String? = null,
    stillSelected: () -> Boolean = { true },
    tor: IsMigrationTorEnabledStorageProvider = mockk(relaxed = true) {
        coEvery { this@mockk.get("reviewed-account") } returns (useTor == true)
    },
    unlocked: () -> Boolean = { true },
    pending: PendingMigrationScheduleRepository = mockk(relaxed = true),
    rounds: PendingKeystoneMigrationPcztsRepository = PendingKeystoneMigrationPcztsRepositoryImpl(),
    restartMigrationScheduleRepository: RestartMigrationScheduleRepository =
        mockk<RestartMigrationScheduleRepository>(relaxed = true) { every { consume(any(), any()) } returns null },
) = MigrationReviewVM(
    access = mockk { every { this@mockk.capture() } returns unlocked },
    args = MigrationReviewArgs(mode, reviewOwner, useTor, restartId),
    migrationTor = tor,
    getOrchardMigrationSdk = getOrchardMigrationSdk,
    pendingKeystonePczts = rounds,
    pendingMigrationScheduleRepository = pending,
    restartMigrationScheduleRepository = restartMigrationScheduleRepository,
    finalizeMigrationSchedule = finalizeMigrationSchedule,
    navigationRouter = router,
    exchangeRateRepository =
        mockk<ExchangeRateRepository>(relaxed = true) {
            every { state } returns rates
        },
    getSelectedWalletAccount = getSelectedWalletAccount,
    getOrchardBalance = mockk<GetOrchardBalanceUseCase> { coEvery { this@mockk() } returns Zatoshi(500_000L) },
    errorStateMapper = mapper,
    zashiSpendingKeyDataSource = zashiSpendingKeyDataSource,
    biometricRepository = mockk<BiometricRepository>(relaxed = true),
    submitProposal = submitProposal,
    entryId = "migration-review",
    migrationWrites = mockk<MigrationWalletWrites> {
        val owner = MigrationWriteOwner("reviewed-account", 0, 0)
        every { captureSelected() } answers { selection() }
        every { currentAccount(owner) } answers { ownerAccount.takeIf { stillSelected() } }
        coEvery { mutate<Boolean>(owner, any()) } coAnswers {
            secondArg<suspend (OrchardMigrationSdk) -> Boolean>().invoke(getOrchardMigrationSdk())
        }
    },
).also { it.beginVisit() }

private class FakeNavigationRouter : NavigationRouter {
    var homeCount = 0
    var backCount = 0
    var busy = false
    var delayed: (() -> NavigationCommand?)? = null
    val forwardedRoutes = mutableListOf<Any>()
    val replacements = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) = Unit

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() = Unit

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
        val entry = mockk<NavBackStackEntry> { every { id } returns "migration-review" }
        val command = block(entry) as? NavigationCommand.FromEntry ?: return
        if (busy) {
            delayed = { command.resolve(entry) }
            return
        }
        when (val action = command.resolve(entry)) {
            NavigationCommand.Back -> backCount++
            NavigationCommand.BackToRoot -> homeCount++
            is NavigationCommand.Forward -> forwardedRoutes.addAll(action.routes)
            is NavigationCommand.ReplaceAll -> replacements.addAll(action.routes)
            else -> error("Unexpected navigation")
        }
    }

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}

private inline fun <reified T : WalletAccount> spendable(): T =
    mockk<T>(relaxed = true) { every { isSpendable } returns true }

private fun retainedRounds(complete: Boolean): PendingKeystoneMigrationPcztsRepository {
    val rounds = PendingKeystoneMigrationPcztsRepositoryImpl()
    val transfer = listOf(1L to byteArrayOf(1))
    val batch = PendingKeystoneMigrationPczts(
        requestId = byteArrayOf(3),
        splitUnsignedPczt = byteArrayOf(4),
        transferUnsignedPczts = transfer,
        roundIndex = if (complete) 2 else 1,
        accumulatedSplitSigned = byteArrayOf(5),
        accumulatedTransferSigned = if (complete) listOf(1L to byteArrayOf(2)) else emptyList(),
    )
    rounds.set("reviewed-account", batch)
    return rounds
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], qualifiers = "en")
class MigrationReviewSupportTest {
    @get:org.junit.Rule val compose = androidx.compose.ui.test.junit4.v2.createComposeRule()

    @Test
    fun priceAndBalanceRefreshKeepTheSameDiagnosticHandoff() = verifyHandoff(switch = false)

    @Test
    fun accountChangeCancelsTheDiagnosticHandoff() = verifyHandoff(switch = true)

    private fun verifyHandoff(switch: Boolean) {
        val router = FakeNavigationRouter()
        val reports = mockk<SendEmailUseCase>()
        val rates = MutableStateFlow<ExchangeRateState>(ExchangeRateState.OptedOut)
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        var launches = 0
        coEvery { reports(any<Exception>(), any()) } coAnswers {
            val current = secondArg<() -> Boolean>()
            pending.await()
            current().also { if (it) launches++ }
        }
        var owner = MigrationWriteOwner("reviewed-account", 0, 0)
        val accounts = MutableStateFlow(spendable<ZodlAccount>())
        val review = vm(
            router,
            selection = { owner },
            rates = rates,
            useTor = null,
            mapper = ErrorMapperUseCase(reports, mockk()),
            getSelectedWalletAccount = mockk {
                every { observe() } returns accounts
                coEvery { this@mockk() } answers { accounts.value }
            },
        )
        val store = androidx.lifecycle.ViewModelStore()
        store.put("review", review)
        try {
            compose.setContent {
                ZcashTheme {
                    review.state.collectAsState().value.error?.let { LceErrorRenderer(it) }
                }
            }
            compose.onNodeWithText("Export diagnostics").performClick()
            compose.runOnIdle {
                coVerify(exactly = 1) { reports(any<Exception>(), any()) }
                rates.value = ExchangeRateState.OptIn
            }
            compose.runOnIdle {
                if (switch) owner = MigrationWriteOwner("replacement", 0, 1)
                accounts.value = spendable<ZodlAccount>()
            }
            compose.runOnIdle {
                assertEquals(0, launches)
                pending.complete(Unit)
            }
            compose.runOnIdle {
                val expected = if (switch) 0 else 1
                assertEquals(expected, launches)
                assertEquals(expected, router.backCount)
            }
        } finally {
            store.clear()
        }
    }
}
