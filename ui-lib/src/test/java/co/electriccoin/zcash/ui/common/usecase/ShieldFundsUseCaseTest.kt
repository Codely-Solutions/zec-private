package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.prepareOwnedShield
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.di.useCaseModule
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.MessageAvailabilityDataSource
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * Shielding outcome routing (MOB-1145): shielding has no pending screen, so every non-success
 * result routes to the error screen - including Partial (which must not be silently ignored) and a
 * resubmittable GrpcFailure - while a full success shows no error.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShieldFundsUseCaseTest {
    private val approve: ReviewShield = { _, valid -> valid() }
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun previewWithoutWalletCannotStartShielding() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>()
        val preview = ShieldFundsUseCase(
            keystoneProposalRepository = mockk(),
            ledgerProposalPipeline = mockk(),
            ledgerNavigator = mockk(),
            zashiProposalRepository = mockk(),
            navigationRouter = router,
            accountDataSource = mockk(),
            navigateToError = mockk(),
            messageAvailabilityDataSource = mockk()
        )
        preview(approve, true) { true }
        advanceUntilIdle()
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun applicationBindingUsesTheSharedGrant() = runTest(dispatcher) {
        val session = AppAccessSession()
        val router = mockk<NavigationRouter>(relaxed = true)
        val account = mockk<ZodlAccount> { every { isSelected } returns true }
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(account))
            every { selectionRevision } returns 0L
        }
        val dependencies = module {
            single { session }
            single { accounts }
            single { router }
            single<KeystoneProposalRepository> { mockk() }
            single<LedgerProposalPipeline> { mockk() }
            single<LedgerNavigator> { mockk() }
            single<ZashiProposalRepository> { mockk() }
            single<NavigateToErrorUseCase> { mockk() }
            single<MessageAvailabilityDataSource> { mockk() }
        }
        val graph = koinApplication { modules(useCaseModule, dependencies) }
        try {
            val shield = graph.koin.get<ShieldFundsUseCase>()
            shield(approve, true) { true }
            verify(exactly = 0) { router.back() }
            session.unlock()
            shield(approve, true) { true }
            verify(exactly = 0) { router.back() }
            session.lock()
            advanceUntilIdle()
            coVerify(exactly = 0) { accounts.confirmSelection(any()) }
        } finally {
            graph.close()
        }
    }

    @Test
    fun partialResultRoutesToError() =
        runTest(dispatcher) {
            val result = SubmitResult.Partial(txIds = listOf("a", "b"), statuses = listOf("success", "notAttempted"))
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            val session = AppAccessSession().apply { unlock() }
            useCase(result, navigateToError, session = session)(approve, false) { true }
            advanceUntilIdle()

            val report = slot<ErrorArgs.ShieldingError>()
            verify(exactly = 1) { navigateToError(capture(report), any()) }
            assertEquals(result, report.captured.error)
            assertEquals(true, report.captured.permitsReport())
            session.lock()
            session.unlock()
            assertEquals(false, report.captured.permitsReport())
        }

    @Test
    fun grpcFailureRoutesToError() =
        runTest(dispatcher) {
            val result = SubmitResult.GrpcFailure(txIds = listOf("a"))
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            useCase(submitResult = result, navigateToError = navigateToError)(approve, false) { true }
            advanceUntilIdle()

            verify(exactly = 1) {
                navigateToError(match<ErrorArgs> { it is ErrorArgs.ShieldingError && it.error == result }, any())
            }
        }

    @Test
    fun successDoesNotRouteToError() =
        runTest(dispatcher) {
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            useCase(SubmitResult.Success(listOf("a")), navigateToError)(approve, false) { true }
            advanceUntilIdle()

            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun ledgerShieldRequiresTheSameVisitUntilTheBoundRouteIsDelivered() = runTest(dispatcher) {
        for (leave in listOf(false, true)) {
            val pipeline = mockk<LedgerProposalPipeline>(relaxed = true)
            val navigator = mockk<LedgerNavigator>(relaxed = true)
            val shield = mockk<ShieldTransactionProposal>()
            val approval = mockk<HardwarePaymentApproval> { every { id } returns "shield" }
            coEvery { pipeline.prepareShield(any()) } returns shield
            every { pipeline.hardwarePayments.approve(shield, any(), null, any()) } returns approval
            every { pipeline.hardwarePayments.find("shield") } returns approval
            val router = mockk<NavigationRouter>()
            var live = true
            var command: NavigationCommand? = null
            every { router.custom(any()) } answers {
                val block = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
                val pending = block(null) as NavigationCommand.FromEntry
                live = !leave
                command = pending.resolve(null)
            }
            val messages = mockk<MessageAvailabilityDataSource>(relaxed = true)
            ledgerUseCase(pipeline, navigator, router = router, messages = messages)(approve, false) { live }
            advanceUntilIdle()
            verify { navigator.approvedSignRoute("shield") }
            assertEquals(!leave, command is NavigationCommand.Forward)
            verify(exactly = if (leave) 0 else 1) { messages.onShieldingInitiated(any()) }
            verify(exactly = if (leave) 1 else 0) { pipeline.clear(shield) }
            verify(exactly = 0) { pipeline.clear() }
        }
    }

    @Test
    fun failureAndCancellationLeaveOtherLedgerProposalsAlone() = runTest(dispatcher) {
        for (cancel in listOf(false, true)) {
            val pipeline = mockk<LedgerProposalPipeline>(relaxed = true)
            val error = if (cancel) CancellationException("cancelled") else IllegalStateException("boom")
            coEvery { pipeline.prepareShield(any()) } throws error
            val navigate = mockk<NavigateToErrorUseCase>(relaxed = true)
            ledgerUseCase(pipeline, navigateToError = navigate)(approve, false) { true }
            advanceUntilIdle()
            verify(exactly = 0) { pipeline.clear() }
            verify(exactly = if (cancel) 0 else 1) {
                navigate(match<ErrorArgs> { it is ErrorArgs.ShieldingGeneralError }, any())
            }
        }
    }

    @Test
    fun shieldPreparationRejectsRevokedOwnersAndReplacedSlots() = runTest(dispatcher) {
        for (replace in listOf(true, false)) {
            val account = mockk<KeystoneAccount>()
            val slot = MutableStateFlow<TransactionProposal?>(null)
            val replacement = mockk<ShieldTransactionProposal>()
            val source = mockk<ProposalDataSource>()
            val shield = mockk<ShieldTransactionProposal>()
            coEvery { source.createShieldProposal(account) } returns shield
            var permitted = true
            val owner = PaymentDraftOwner(account, null) { permitted }
            assertFailsWith<CancellationException> {
                slot.prepareOwnedShield(owner, source, { proposal, selected ->
                    assertEquals(account, selected)
                    assertEquals(shield, proposal)
                    if (replace) slot.value = replacement else permitted = false
                    mockk<Pczt>()
                }, { _, _, _ -> error("stale installation") }, { slot.compareAndSet(it, null) })
            }
            assertEquals(if (replace) replacement else null, slot.value)
        }
    }

    @Test
    fun lockOrAccountChangeWhileConfirmingStopsShielding() = runTest(dispatcher) {
        for (relock in listOf(true, false)) {
            val access = AppAccessSession().apply { unlock() }
            val account = mockk<ZodlAccount> { every { isSelected } returns true }
            val software = mockk<ZashiProposalRepository>()
            var revision = 0L
            val accounts = mockk<AccountDataSource> {
                every { allAccounts } returns MutableStateFlow(listOf(account))
                every { selectionRevision } answers { revision }
                coEvery { confirmSelection(account) } answers {
                    if (relock) {
                        access.lock()
                        access.unlock()
                    } else {
                        revision++
                    }
                    ConfirmedAccountSelection { true }
                }
            }
            val router = mockk<NavigationRouter>(relaxed = true)
            val shield = ShieldFundsUseCase(
                keystoneProposalRepository = mockk(),
                ledgerProposalPipeline = mockk(),
                ledgerNavigator = mockk(),
                zashiProposalRepository = software,
                access = access,
                navigationRouter = router,
                accountDataSource = accounts,
                navigateToError = mockk(),
                messageAvailabilityDataSource = mockk(relaxed = true)
            )
            shield(approve, true) { true }
            verify(exactly = 0) { router.back() }
            advanceUntilIdle()
            verify(exactly = 0) { router.back() }
            coVerify(exactly = 1) { accounts.confirmSelection(account) }
            coVerify(exactly = 0) { software.submitShield(any(), any(), any()) }
        }
    }

    @Test
    fun reconnectKeepsShieldingAvailableAndReportsTheOutcomeAfterEngineReplacement() = runTest(dispatcher) {
        val account = mockk<ZodlAccount> { every { isSelected } returns true }
        var available = false
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(account))
            every { selectionRevision } returns 0L
            coEvery { confirmSelection(account) } answers {
                if (available) ConfirmedAccountSelection { available } else null
            }
        }
        val failure = SubmitResult.Error(IllegalStateException("Interrupted"))
        val software = mockk<ZashiProposalRepository> {
            coEvery { submitShield(account, any(), any()) } coAnswers {
                check(secondArg<suspend (ShieldTransactionProposal) -> Boolean>()(mockk()))
                available = false
                failure
            }
        }
        val errors = mockk<NavigateToErrorUseCase>(relaxed = true)
        val messages = mockk<MessageAvailabilityDataSource>(relaxed = true)
        val shield = ShieldFundsUseCase(
            keystoneProposalRepository = mockk(),
            ledgerProposalPipeline = mockk(),
            ledgerNavigator = mockk(),
            zashiProposalRepository = software,
            access = AppAccessSession().apply { unlock() },
            navigationRouter = mockk(relaxed = true),
            accountDataSource = accounts,
            navigateToError = errors,
            messageAvailabilityDataSource = messages
        )
        shield(approve, true) { true }
        advanceUntilIdle()
        verify(exactly = 0) { messages.onShieldingInitiated(any()) }
        coVerify(exactly = 0) { software.submitShield(any(), any(), any()) }
        verify(exactly = 1) { errors(match<ErrorArgs> { it is ErrorArgs.ShieldingError }, any()) }

        available = true
        shield(approve, false) { true }
        advanceUntilIdle()
        verify(exactly = 1) { messages.onShieldingInitiated(account) }
        verify(exactly = 1) {
            errors(match<ErrorArgs> { it is ErrorArgs.ShieldingError && it.error == failure }, any())
        }
    }

    @Test
    fun staleDialogCannotCloseOrBeginConfirmation() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>()
        val shield = useCase(SubmitResult.Success(listOf("a")), mockk(), router)
        shield(approve, true) { false }
        advanceUntilIdle()
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun preparationReportOutlivesTheOriginButNotTheUnlock() = runTest(dispatcher) {
        val errors = mockk<NavigateToErrorUseCase>(relaxed = true)
        val session = AppAccessSession().apply { unlock() }
        val shield = useCase(SubmitResult.Success(listOf("a")), errors, session = session)
        var active = true
        shield({ _, _ -> error("Review unavailable") }, true) { active }
        advanceUntilIdle()
        val report = slot<ErrorArgs.ShieldingGeneralError>()
        verify(exactly = 1) { errors(capture(report), any()) }
        active = false // The error dialog pauses the originating entry.
        assertEquals(true, report.captured.permitsReport())
        session.lock()
        session.unlock()
        assertEquals(false, report.captured.permitsReport())
    }

    @Test
    fun abandonedSoftwarePreparationCannotOpenAnErrorOnAnotherScreen() = runTest(dispatcher) {
        val errors = mockk<NavigateToErrorUseCase>(relaxed = true)
        val shield = useCase(SubmitResult.Success(listOf("a")), errors)
        var active = true
        shield({ _, _ ->
            active = false
            error("Review unavailable")
        }, true) { active }
        advanceUntilIdle()
        verify(exactly = 0) { errors(any(), any()) }
    }

    @Test
    fun softwareClosesOnlyTheApprovedOriginWhileCurrent() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>(relaxed = true)
        val shield = useCase(SubmitResult.Success(listOf("a")), mockk(), router)
        var active = true
        var pending: NavigationCommand.FromEntry? = null
        every { router.custom(any()) } answers {
            val block = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            pending = block(null) as NavigationCommand.FromEntry
        }
        shield({ _, _ -> false }, true) { active }
        advanceUntilIdle()
        verify(exactly = 0) { router.custom(any()) }
        shield(approve, true) { active }
        verify(exactly = 0) { router.custom(any()) }
        advanceUntilIdle()
        assertEquals(NavigationCommand.Back, pending?.resolve(null))
        active = false
        assertEquals(null, pending?.resolve(null))
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun cancellingHardwareReviewReleasesOnlyItsProposal() = runTest(dispatcher) {
        val pipeline = mockk<LedgerProposalPipeline>(relaxed = true)
        val shield = mockk<ShieldTransactionProposal>()
        coEvery { pipeline.prepareShield(any()) } returns shield
        ledgerUseCase(pipeline)({ _, _ -> false }, false) { true }
        advanceUntilIdle()
        verify(exactly = 1) { pipeline.clear(shield) }
        verify(exactly = 0) { pipeline.hardwarePayments.approve(any(), any(), any(), any()) }
    }

    private fun useCase(
        submitResult: SubmitResult,
        navigateToError: NavigateToErrorUseCase,
        router: NavigationRouter = mockk(relaxed = true),
        session: AppAccessSession = AppAccessSession().apply { unlock() },
    ) = ShieldFundsUseCase(
        access = session,
        keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true),
        ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true),
        ledgerNavigator = mockk<LedgerNavigator>(relaxed = true),
        zashiProposalRepository =
            mockk<ZashiProposalRepository>(relaxed = true) {
                coEvery { submitShield(any(), any(), any()) } coAnswers {
                    val review = secondArg<suspend (ShieldTransactionProposal) -> Boolean>()
                    if (review(mockk())) submitResult else null
                }
            },
        navigationRouter = router,
        accountDataSource =
            mockk<AccountDataSource> {
                val selected = mockk<ZodlAccount> { every { isSelected } returns true }
                every { selectionRevision } returns 0L
                every { allAccounts } returns MutableStateFlow(listOf(selected))
                coEvery { confirmSelection(selected) } returns ConfirmedAccountSelection { true }
            },
        navigateToError = navigateToError,
        messageAvailabilityDataSource = mockk<MessageAvailabilityDataSource>(relaxed = true)
    )

    private fun ledgerUseCase(
        ledgerProposalPipeline: LedgerProposalPipeline,
        ledgerNavigator: LedgerNavigator = mockk(relaxed = true),
        navigateToError: NavigateToErrorUseCase = mockk(relaxed = true),
        router: NavigationRouter = mockk(relaxed = true),
        messages: MessageAvailabilityDataSource = mockk(relaxed = true),
    ) = ShieldFundsUseCase(
        access = AppAccessSession().apply { unlock() },
        keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true),
        ledgerProposalPipeline = ledgerProposalPipeline,
        ledgerNavigator = ledgerNavigator,
        zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true),
        navigationRouter = router,
        accountDataSource =
            mockk<AccountDataSource> {
                val selected = mockk<LedgerAccount> { every { isSelected } returns true }
                every { selectionRevision } returns 0L
                every { allAccounts } returns MutableStateFlow(listOf(selected))
                coEvery { confirmSelection(selected) } returns ConfirmedAccountSelection { true }
            },
        navigateToError = navigateToError,
        messageAvailabilityDataSource = messages
    )
}
