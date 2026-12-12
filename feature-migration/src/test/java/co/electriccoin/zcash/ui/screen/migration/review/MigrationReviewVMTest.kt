package co.electriccoin.zcash.ui.screen.migration.review

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.NoteSplitProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationReviewVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun softwareSweepUsesTheProposalFromTheDisplayedReview() = runTest {
        verifyReviewedSweep(spendable<ZodlAccount>())
    }

    @Test
    fun keystoneSweepUsesTheProposalFromTheDisplayedReview() = runTest {
        verifyReviewedSweep(spendable<KeystoneAccount>())
    }

    @Test
    fun protectedSweepAdmissionEndsWhenTheWalletRouteChanges() = runTest {
        val proposal = mockk<Proposal> { coEvery { totalFeeRequired() } returns Zatoshi(1_000L) }
        val sdk = mockk<OrchardMigrationSdk> { coEvery { proposeImmediateMigration() } returns proposal }
        val submit = mockk<SubmitProposalUseCase>(relaxed = true)
        val generation = MutableStateFlow(0L)
        var torCurrent = true
        val gate = mockk<WalletSdkTransportGate> {
            every { captureTorPermit(generation) } returns { torCurrent }
        }
        val activePermit = slot<() -> Boolean>()
        val vm = vm(
            router = FakeNavigationRouter(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            submitProposal = submit,
            args = MigrationReviewArgs(MigrationMode.IMMEDIATE, "reviewed-account", useTor = true),
            walletProvider = mockk { every { readGeneration } returns generation },
            transportGate = gate,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertNotNull(vm.state.value.content).onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            submit.submitMigrationSweep(refEq(proposal), any(), any(), "migration-review", capture(activePermit))
        }
        assertTrue(activePermit.captured())
        torCurrent = false
        assertFalse(activePermit.captured())
        collection.cancel()
    }

    private suspend fun TestScope.verifyReviewedSweep(account: WalletAccount) {
        val proposal = mockk<Proposal> { coEvery { totalFeeRequired() } returns Zatoshi(1_000L) }
        val sdk = mockk<OrchardMigrationSdk> { coEvery { proposeImmediateMigration() } returns proposal }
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
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertNotNull(vm.state.value.content).onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            submit.submitMigrationSweep(refEq(proposal), Zatoshi(500_000L), refEq(account), "migration-review", any())
        }
        collection.cancel()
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
                    every { consume(any()) } returns restartSchedule
                }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    mode = MigrationMode.AUTOMATIC,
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
            coVerify(exactly = 1) { restartRepo.consume(any()) }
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
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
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
    fun automaticNoteSplitNeedsExplicitDirectApprovalAndDerivesScheduleBeforeSubmitting() =
        runTest {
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
                    coEvery { submitNoteSplit(splitProposal, usk) } returns
                        TransferResult.Success(TransactionId.new("splittx".toByteArray()))
                }
            val finalizeMigrationSchedule = mockk<FinalizeMigrationScheduleUseCase>(relaxed = true)
            for (unapproved in listOf(
                MigrationReviewArgs(MigrationMode.AUTOMATIC),
                MigrationReviewArgs(MigrationMode.AUTOMATIC, "reviewed-account", useTor = true),
                MigrationReviewArgs(MigrationMode.AUTOMATIC, "another-account", useTor = false),
            )) {
                val refused = vm(
                    router = FakeNavigationRouter(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    finalizeMigrationSchedule = finalizeMigrationSchedule,
                    args = unapproved,
                )
                advanceUntilIdle()
                invokeOnConfirmAutomatic(refused, scheduleFromSplit)
                advanceUntilIdle()
            }
            coVerify(exactly = 0) { sdk.submitNoteSplit(any(), any()) }

            val vm =
                vm(
                    router = router,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    zashiSpendingKeyDataSource = mockk { coEvery { getZashiSpendingKey() } returns usk },
                    finalizeMigrationSchedule = finalizeMigrationSchedule,
                    args = MigrationReviewArgs(MigrationMode.AUTOMATIC, "reviewed-account", useTor = false),
                )

            advanceUntilIdle()
            invokeOnConfirmAutomatic(vm, scheduleFromSplit)
            advanceUntilIdle()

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
            coVerify(exactly = 0) { submitProposal.submitMigrationSweep(any(), any(), any(), any(), any()) }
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
            coVerify(exactly = 0) { finalizeMigrationSchedule(any(), any(), any()) }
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

    private fun invokeOnConfirmAutomatic(vm: MigrationReviewVM, sched: MigrationSchedule) {
        val method =
            MigrationReviewVM::class.java.getDeclaredMethod("onConfirmAutomatic", MigrationSchedule::class.java)
        method.isAccessible = true
        method.invoke(vm, sched)
    }

    // MigrationReviewVM's IMMEDIATE-mode `onConfirm` callback only becomes reachable through
    // `state.value.content`, which is backed by a `combine(...).stateIn(WhileSubscribed)` chain
    // that (by design, same as every other LCE-driven VM in this codebase, e.g.
    // MigrationCompleteVM) only starts computing once actively collected — exercising it through a
    // real subscriber is exactly the kind of Flow-timing plumbing this test isn't meant to be
    // about. `MigrationCompleteVMTest.invokeOnDone` establishes the same
    // call-the-private-handler-via-reflection pattern for the identical reason.
    private fun vm(
        router: NavigationRouter,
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
        restartMigrationScheduleRepository: RestartMigrationScheduleRepository =
            mockk<RestartMigrationScheduleRepository>(relaxed = true) { every { consume(any()) } returns null },
        args: MigrationReviewArgs = MigrationReviewArgs(
            mode,
            "reviewed-account",
            useTor = false.takeIf { mode == MigrationMode.IMMEDIATE },
        ),
        walletProvider: PersistableWalletProvider = mockk(relaxed = true),
        transportGate: WalletSdkTransportGate = mockk(relaxed = true),
    ) = MigrationReviewVM(
        args = args,
        getOrchardMigrationSdk = getOrchardMigrationSdk,
        pendingMigrationScheduleRepository = mockk<PendingMigrationScheduleRepository>(relaxed = true),
        restartMigrationScheduleRepository = restartMigrationScheduleRepository,
        finalizeMigrationSchedule = finalizeMigrationSchedule,
        navigationRouter = router,
        exchangeRateRepository =
            mockk<ExchangeRateRepository>(relaxed = true) {
                every { state } returns MutableStateFlow(ExchangeRateState.OptedOut)
            },
        getSelectedWalletAccount = getSelectedWalletAccount,
        getOrchardBalance = mockk<GetOrchardBalanceUseCase> { coEvery { this@mockk() } returns Zatoshi(500_000L) },
        errorStateMapper = mockk<ErrorMapperUseCase>(relaxed = true),
        zashiSpendingKeyDataSource = zashiSpendingKeyDataSource,
        biometricRepository = mockk<BiometricRepository>(relaxed = true),
        submitProposal = submitProposal,
        migrationTorEnabled = mockk<IsMigrationTorEnabledStorageProvider>(relaxed = true),
        walletProvider = walletProvider,
        transportGate = transportGate,
        entryId = "migration-review",
        migrationWrites = mockk<MigrationWalletWrites> {
            val owner = MigrationWriteOwner("reviewed-account", 0, 0)
            every { captureSelected() } returns owner
            every { currentAccount(owner) } returns ownerAccount
            coEvery { mutate<Boolean>(owner, any()) } coAnswers {
                secondArg<suspend (OrchardMigrationSdk) -> Boolean>().invoke(getOrchardMigrationSdk())
            }
        },
    )

    private class FakeNavigationRouter : NavigationRouter {
        val forwardedRoutes = mutableListOf<Any>()

        override fun forward(vararg routes: Any) {
            forwardedRoutes.addAll(routes)
        }

        override fun replace(vararg routes: Any) = Unit

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() = Unit

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }

    private inline fun <reified T : WalletAccount> spendable(): T =
        mockk<T>(relaxed = true) { every { isSpendable } returns true }
}
