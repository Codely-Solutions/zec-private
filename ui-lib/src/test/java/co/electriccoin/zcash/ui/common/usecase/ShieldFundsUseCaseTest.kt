package co.electriccoin.zcash.ui.common.usecase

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
        preview(true) { true }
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
            shield(true) { true }
            verify(exactly = 0) { router.back() }
            session.unlock()
            shield(true) { true }
            verify(exactly = 1) { router.back() }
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

            useCase(submitResult = result, navigateToError = navigateToError)(false) { true }
            advanceUntilIdle()

            verify(exactly = 1) { navigateToError(ErrorArgs.ShieldingError(result), any()) }
        }

    @Test
    fun grpcFailureRoutesToError() =
        runTest(dispatcher) {
            val result = SubmitResult.GrpcFailure(txIds = listOf("a"))
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            useCase(submitResult = result, navigateToError = navigateToError)(false) { true }
            advanceUntilIdle()

            verify(exactly = 1) { navigateToError(ErrorArgs.ShieldingError(result), any()) }
        }

    @Test
    fun successDoesNotRouteToError() =
        runTest(dispatcher) {
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            useCase(SubmitResult.Success(listOf("a")), navigateToError)(false) { true }
            advanceUntilIdle()

            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun ledgerAccountCreatesProposalAndPcztThenOpensTheSignSheet() =
        runTest(dispatcher) {
            val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
            val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)

            ledgerUseCase(
                ledgerProposalPipeline = ledgerProposalPipeline,
                ledgerNavigator = ledgerNavigator
            )(false) { true }
            advanceUntilIdle()

            coVerify(exactly = 1) { ledgerProposalPipeline.createShieldProposal() }
            coVerify(exactly = 1) { ledgerProposalPipeline.createPCZTFromProposal() }
            verify(exactly = 1) { ledgerNavigator.forwardToSign() }
            coVerify(exactly = 0) { ledgerProposalPipeline.clear() }
        }

    @Test
    fun aLedgerFailureClearsTheProposalAndShowsTheShieldingGeneralError() =
        runTest(dispatcher) {
            val ledgerProposalPipeline =
                mockk<LedgerProposalPipeline>(relaxed = true) {
                    coEvery { createShieldProposal() } throws RuntimeException("boom")
                }
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            ledgerUseCase(
                ledgerProposalPipeline = ledgerProposalPipeline,
                navigateToError = navigateToError
            )(false) { true }
            advanceUntilIdle()

            coVerify(exactly = 1) { ledgerProposalPipeline.clear() }
            verify(exactly = 1) { navigateToError(match<ErrorArgs> { it is ErrorArgs.ShieldingGeneralError }, any()) }
        }

    @Test
    fun aCancelledLedgerShieldClearsTheProposalWithoutShowingAnError() =
        runTest(dispatcher) {
            val ledgerProposalPipeline =
                mockk<LedgerProposalPipeline>(relaxed = true) {
                    coEvery { createPCZTFromProposal() } throws CancellationException("cancelled")
                }
            val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

            ledgerUseCase(
                ledgerProposalPipeline = ledgerProposalPipeline,
                ledgerNavigator = ledgerNavigator,
                navigateToError = navigateToError
            )(false) { true }
            advanceUntilIdle()

            coVerify(exactly = 1) { ledgerProposalPipeline.clear() }
            verify(exactly = 0) { navigateToError(any(), any()) }
            verify(exactly = 0) { ledgerNavigator.forwardToSign() }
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
            shield(true) { true }
            verify(exactly = 1) { router.back() }
            advanceUntilIdle()
            verify(exactly = 1) { router.back() }
            coVerify(exactly = 1) { accounts.confirmSelection(account) }
            coVerify(exactly = 0) { software.submitShield(any(), any()) }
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
            coEvery { submitShield(account, any()) } answers {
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
        shield(true) { true }
        advanceUntilIdle()
        verify(exactly = 0) { messages.onShieldingInitiated() }
        coVerify(exactly = 0) { software.submitShield(any(), any()) }
        verify(exactly = 1) { errors(match<ErrorArgs> { it is ErrorArgs.ShieldingError }, any()) }

        available = true
        shield(false) { true }
        advanceUntilIdle()
        verify(exactly = 1) { messages.onShieldingInitiated() }
        verify(exactly = 1) { errors(ErrorArgs.ShieldingError(failure), any()) }
    }

    @Test
    fun staleDialogCannotCloseOrBeginConfirmation() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>()
        val shield = useCase(SubmitResult.Success(listOf("a")), mockk(), router)
        shield(true) { false }
        advanceUntilIdle()
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun softwareShieldClosesDialogAtTapOnly() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>(relaxed = true)
        val shield = useCase(SubmitResult.Success(listOf("a")), mockk(), router)
        shield(true) { true }
        verify(exactly = 1) { router.back() }
        advanceUntilIdle()
        verify(exactly = 1) { router.back() }
        shield(false) { true }
        advanceUntilIdle()
        verify(exactly = 1) { router.back() }
    }

    private fun useCase(
        submitResult: SubmitResult,
        navigateToError: NavigateToErrorUseCase,
        router: NavigationRouter = mockk(relaxed = true),
    ) = ShieldFundsUseCase(
        access = AppAccessSession().apply { unlock() },
        keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true),
        ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true),
        ledgerNavigator = mockk<LedgerNavigator>(relaxed = true),
        zashiProposalRepository =
            mockk<ZashiProposalRepository>(relaxed = true) {
                coEvery { submitShield(any(), any()) } returns submitResult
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
    ) = ShieldFundsUseCase(
        access = AppAccessSession().apply { unlock() },
        keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true),
        ledgerProposalPipeline = ledgerProposalPipeline,
        ledgerNavigator = ledgerNavigator,
        zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true),
        navigationRouter = mockk<NavigationRouter>(relaxed = true),
        accountDataSource =
            mockk<AccountDataSource> {
                val selected = mockk<LedgerAccount> { every { isSelected } returns true }
                every { selectionRevision } returns 0L
                every { allAccounts } returns MutableStateFlow(listOf(selected))
                coEvery { confirmSelection(selected) } returns ConfirmedAccountSelection { true }
            },
        navigateToError = navigateToError,
        messageAvailabilityDataSource = mockk<MessageAvailabilityDataSource>(relaxed = true)
    )
}
