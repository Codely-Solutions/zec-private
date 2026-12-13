package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.Navigator
import co.electriccoin.zcash.ui.collectPendingForwards
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchException
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.SwapAssetCacheProvider
import co.electriccoin.zcash.ui.common.provider.SwapRequestAdmission
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Test
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Coverage of [RequestSwapQuoteUseCase]'s orchestration: for each public request method, both account
 * types on the proposal-creating paths and every failure branch (TEX-unsupported, insufficient-funds,
 * generic). Driven via the public methods with runBlocking — the use case manages its own dispatchers
 * (the NEAR data-source test uses the same pattern). Quote validation itself now lives in
 * [co.electriccoin.zcash.ui.common.repository.SwapRepository] and is covered by its test.
 *
 * Notes on cells deliberately not enumerated: flex input never creates a proposal, so it has no
 * account/failure cells; and a Zashi account never produces a TEX-unsupported error, so that cell is
 * meaningless.
 */
@Suppress("TooManyFunctions", "LargeClass")
class RequestSwapQuoteUseCaseTest {
    private val zec = SwapAssetTestFixture.zecAsset()
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")

    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)
    private val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true) {
        coEvery { createExactInputSwapProposal(any(), any(), any()) } coAnswers { preparedInput(secondArg()) }
        coEvery { createExactOutputSwapProposal(any(), any(), any()) } coAnswers { preparedOutput(secondArg()) }
    }
    private val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true) {
        coEvery { createExactInputSwapProposal(any(), any(), any()) } coAnswers { preparedInput(secondArg()) }
        coEvery { createExactOutputSwapProposal(any(), any(), any()) } coAnswers { preparedOutput(secondArg()) }
    }
    private val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true) {
        coEvery { createExactInputSwapProposal(any(), any(), any()) } coAnswers { preparedInput(secondArg()) }
        coEvery { createExactOutputSwapProposal(any(), any(), any()) } coAnswers { preparedOutput(secondArg()) }
    }
    private val swapRepository = mockk<SwapRepository>(relaxed = true)
    private val accountDataSource = mockk<AccountDataSource>()
    private val synchronizer = mockk<Synchronizer>()
    private val access = AppAccessSession().apply { unlock() }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = StandardTestDispatcher()

    @OptIn(ExperimentalCoroutinesApi::class)
    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @OptIn(ExperimentalCoroutinesApi::class)
    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun quoteFinishingAfterExternalNavigationCannotPrepareOrConsumeReview() = runTest(dispatcher) {
        val result = SwapQuoteData.Success(swapQuote(zec, btc))
        val instance = useCase(result)
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("swap-entry", "Swap"))
        val responses = MutableStateFlow<SwapQuoteData?>(SwapQuoteData.Loading)
        every { navigationRouter.activeEntry } returns active
        every { swapRepository.quote } returns responses
        val request = launch {
            instance.requestExactInput(
                BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE,
                canNavigateToSwapQuote = { true }, sourceEntryId = "swap-entry"
            )
        }
        runCurrent()
        coVerify(exactly = 1) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
        active.value = ActiveNavigationEntry("scanner", "Scanner")
        runCurrent()
        responses.value = result
        request.join()
        assertFalse(request.isActive)
        coVerify(exactly = 0) { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
        verify(exactly = 0) { swapRepository.consumeReview(any()) }
        verify(exactly = 0) { navigationRouter.custom(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun repositoryQuoteStopsAtTheOriginalFormGrantAndWalletBoundaries() = runTest(dispatcher) {
        for (mode in SwapMode.entries) {
            val wallet = WalletWriteAccess()
            val source = ActiveNavigationEntry("quote-form", "Swap", routeActivation = 4L)
            val active = MutableStateFlow<ActiveNavigationEntry?>(source)
            val started = CompletableDeferred<Unit>()
            val resumeTransport = CompletableDeferred<Unit>()
            var attempted = false
            every { navigationRouter.activeEntry } returns active
            val data = mockk<SwapDataSource> {
                coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    val admission = checkNotNull(currentCoroutineContext()[SwapRequestAdmission.Key])
                    withContext(NonCancellable) {
                        started.complete(Unit)
                        resumeTransport.await()
                        attempted = admission.permits()
                    }
                    error("Synthetic quote transport ended")
                }
            }
            val repository = SwapRepositoryImpl(data, mockk()).apply {
                scope = backgroundScope
                assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
            }
            val instance = useCase(SwapQuoteData.Success(flexQuote()), repository = repository, wallet = wallet)
            val recipient = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
            val request = launch {
                when (mode) {
                    SwapMode.EXACT_INPUT -> instance.requestExactInput(
                        BigDecimal.ONE, recipient, btc, BigDecimal.ONE, { true }, sourceEntryId = source.id
                    )
                    SwapMode.EXACT_OUTPUT -> instance.requestExactOutput(
                        BigDecimal.ONE, recipient, btc, BigDecimal.ONE, { true }, sourceEntryId = source.id
                    )
                    SwapMode.FLEX_INPUT -> instance.requestFlexInputIntoZec(
                        BigDecimal.ONE, recipient, btc, BigDecimal.ONE, { true }, sourceEntryId = source.id
                    )
                }
            }
            started.await()
            assertEquals(SwapQuoteData.Loading, repository.quote.value)
            when (mode) {
                SwapMode.EXACT_INPUT -> {
                    active.value = ActiveNavigationEntry("other", "Other", routeActivation = 5L)
                    active.value = source.copy(routeActivation = 6L)
                }
                SwapMode.EXACT_OUTPUT -> {
                    access.lock()
                    access.unlock()
                }
                SwapMode.FLEX_INPUT -> wallet.beginReset()
            }
            resumeTransport.complete(Unit)
            request.join()
            assertFalse(attempted, "$mode must not dispatch from a revoked form")
            assertEquals(null, repository.quote.value)
        }
    }

    @Test
    fun outgoingTransportCannotStartAfterItsAccountOrEngineChanges() = runTest(dispatcher) {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            var selectionCurrent = true
            var engineCurrent = true
            val pendingTransport = CompletableDeferred<Unit>()
            val resumeTransport = CompletableDeferred<Unit>()
            val attempted = CompletableDeferred<Boolean>()
            val data = mockk<SwapDataSource> {
                coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    val admission = checkNotNull(currentCoroutineContext()[SwapRequestAdmission.Key])
                    pendingTransport.complete(Unit)
                    resumeTransport.await()
                    if (!admission.beginDirectAttempt()) {
                        attempted.complete(false)
                        throw java.io.IOException("Synthetic transport admission refused")
                    }
                    attempted.complete(true)
                    error("Synthetic transport ended")
                }
            }
            val repository = SwapRepositoryImpl(data, mockk()).apply {
                scope = backgroundScope
                assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
            }
            val instance = useCase(SwapQuoteData.Success(swapQuote(zec, btc)), repository = repository)
            coEvery { accountDataSource.confirmSelection(any()) } returns ConfirmedAccountSelection(
                { selectionCurrent }, { engineCurrent }
            )
            val recipient = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
            val request = launch {
                if (mode == SwapMode.EXACT_INPUT) {
                    instance.requestExactInput(BigDecimal.ONE, recipient, btc, BigDecimal.ONE, { true })
                } else {
                    instance.requestExactOutput(BigDecimal.ONE, recipient, btc, BigDecimal.ONE, { true })
                }
            }

            pendingTransport.await()
            if (mode == SwapMode.EXACT_INPUT) selectionCurrent = false else engineCurrent = false
            resumeTransport.complete(Unit)
            request.join()
            assertFalse(attempted.await(), "$mode must refuse the original refund address")
            assertEquals(null, repository.quote.value)
        }
    }

    @Test
    fun fractionalInputCannotReachAddressAllocationOrQuoteInEitherDirection() = runBlocking {
        val instance = useCase(swapQuote(zec, btc))
        val address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
        for (amount in listOf(BigDecimal("0.100000009"), BigDecimal("0.000000009"))) {
            instance.requestExactInput(amount, address, btc, BigDecimal.ONE, { true })
            instance.requestFlexInputIntoZec(amount, address, btc, BigDecimal.ONE, { true })
        }

        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun resultIsConsumedOnlyWhenItsExactFormReceivesTheNavigation() = runTest(dispatcher) {
        val result = SwapQuoteData.Success(flexQuote())
        val instance = useCase(result)
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("swap-entry", "Swap"))
        val pending = PendingNavigation()
        every { navigationRouter.activeEntry } returns active
        every { navigationRouter.pendingNavigation } returns pending

        instance.requestFlexInputIntoZec(
            BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE,
            canNavigateToSwapQuote = { true }, sourceEntryId = "swap-entry"
        )
        val command = pending.commands.value.getValue("swap-entry")
        assertEquals("swap-entry", command.sourceEntryId)
        verify(exactly = 0) { swapRepository.consumeReview(any()) }
        assertEquals(NavigationCommand.Forward(listOf(SwapQuoteArgs)), command.buildCommand())
        verify(exactly = 1) { swapRepository.consumeReview(result) }
    }

    @Test
    fun aReadyQuoteCanResumeItsFormButCannotCrossAnAppRelock() = runTest(dispatcher) {
        val result = SwapQuoteData.Success(flexQuote())
        val instance = useCase(result)
        val source = ActiveNavigationEntry("swap-entry", "Swap", routeActivation = 4L)
        val active = MutableStateFlow<ActiveNavigationEntry?>(source)
        val pending = PendingNavigation()
        every { navigationRouter.activeEntry } returns active
        every { navigationRouter.pendingNavigation } returns pending

        instance.requestFlexInputIntoZec(
            BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE,
            canNavigateToSwapQuote = { true }, sourceEntryId = source.id
        )

        val command = pending.commands.value.getValue(source.id)
        active.value = source.copy(hostResumed = false)
        assertTrue(command.isStillAllowed())
        active.value = source
        assertTrue(command.isStillAllowed())
        access.lock()
        access.unlock()
        assertFalse(command.isStillAllowed())
        verify(exactly = 0) { swapRepository.consumeReview(any()) }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun restoringAPausedFormPreservesItsPreparedQuoteUntilTheGrantIsPermanentlyLost() = runTest(dispatcher) {
        val quote = swapQuote(originAsset = zec, destinationAsset = btc)
        val request = useCase(quote, keystone())
        val prepared = mockk<ExactInputSwapTransactionProposal> { every { this@mockk.quote } returns quote }
        every { keystoneProposalRepository.transactionProposal } returns MutableStateFlow(prepared)
        coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), refEq(quote), any()) } returns prepared
        val source = ActiveNavigationEntry("swap-entry", "Swap", routeActivation = 4L)
        val active = MutableStateFlow<ActiveNavigationEntry?>(source)
        val pending = PendingNavigation()
        every { navigationRouter.activeEntry } returns active
        every { navigationRouter.pendingNavigation } returns pending
        request.requestExactInput(
            BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE,
            canNavigateToSwapQuote = { true }, sourceEntryId = source.id,
        )
        val publication = swapRepository.quote.value as SwapQuoteData.Success

        active.value = source.copy(hostResumed = false)
        val navigator = mockk<Navigator>(relaxed = true)
        backgroundScope.launch {
            navigationRouter.collectPendingForwards(navigator) { active.value?.hostResumed == true }
        }
        runCurrent()
        assertTrue(source.id in pending.commands.value)
        verify(exactly = 0) { keystoneProposalRepository.clear(prepared) }

        access.lock()
        access.unlock()
        active.value = source
        runCurrent()

        assertTrue(pending.commands.value.isEmpty())
        verify(exactly = 1) { keystoneProposalRepository.clear(prepared) }
        verify(exactly = 1) { swapRepository.clearQuote(publication) }
        verify(exactly = 0) { swapRepository.consumeReview(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aPausedProviderErrorIsRetiredWhenItsOriginalGrantIsLost() = runTest(dispatcher) {
        for (failure in listOf(
            TestException(),
            mismatchError(SwapMode.EXACT_INPUT, SwapQuoteMismatchType.REQUESTED_AMOUNT).exception,
        )) {
            val sourceEntry = ActiveNavigationEntry("swap-entry", "Swap", routeActivation = 4L)
            val active = MutableStateFlow<ActiveNavigationEntry?>(sourceEntry)
            val pending = PendingNavigation()
            every { navigationRouter.activeEntry } returns active
            every { navigationRouter.pendingNavigation } returns pending
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val source = mockk<SwapDataSource> {
                coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    entered.complete(Unit)
                    release.await()
                    throw failure
                }
            }
            val repository = SwapRepositoryImpl(source, mockk()).apply {
                scope = backgroundScope
                assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
            }
            val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, failure), zodl(), repository)
            val navigator = mockk<Navigator>(relaxed = true)
            val observer = backgroundScope.launch {
                navigationRouter.collectPendingForwards(navigator) { active.value?.hostResumed == true }
            }
            val request = launch {
                instance.requestExactInput(
                    BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE,
                    canNavigateToSwapQuote = { true }, sourceEntryId = sourceEntry.id
                )
            }
            entered.await()
            active.value = sourceEntry.copy(hostResumed = false)
            release.complete(Unit)
            request.join()
            runCurrent()
            assertTrue(sourceEntry.id in pending.commands.value)
            assertTrue(repository.quote.value is SwapQuoteData.Error)

            access.lock()
            access.unlock()
            active.value = sourceEntry
            runCurrent()
            assertTrue(pending.commands.value.isEmpty())
            assertNull(repository.quote.value)
            assertNull(repository.consumeReview())
            observer.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reviewCannotBeConsumedBeforeTheProposalAndRoutesOnceAfter() = runTest(dispatcher) {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
        val quote = swapQuote(originAsset = zec, destinationAsset = btc, mode = mode)
        val request = useCase(quote, zodl())
        val quoteFlow = MutableStateFlow<SwapQuoteData?>(SwapQuoteData.Loading)
        every { swapRepository.quote } returns quoteFlow
        val readiness = co.electriccoin.zcash.ui.common.repository.SwapRepositoryImpl(mockk(), mockk())
        readiness.assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
        every { swapRepository.markReviewReady(any()) } answers {
            readiness.quote.value = quoteFlow.value
            readiness.markReviewReady(firstArg())
        }
        every { swapRepository.consumeReview(any()) } answers { readiness.consumeReview(firstArg()) }
        every { swapRepository.isReviewCurrent(any()) } answers { readiness.isReviewCurrent(firstArg()) }
        coEvery { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) } coAnswers {
            quoteFlow.value = SwapQuoteData.Success(quote)
        }
        coEvery { swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any()) } coAnswers {
            quoteFlow.value = SwapQuoteData.Success(quote)
        }
        val router = NavigationRouterImpl()
        every { navigationRouter.forward(SwapQuoteArgs) } answers { router.forward(SwapQuoteArgs) }
        val commands = mutableListOf<BaseNavigationCommand>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            router.observePipeline().collect { commands.add(it) }
        }
        val proposalStarted = CompletableDeferred<Unit>()
        val finishProposal = CompletableDeferred<Unit>()
        coEvery { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) } coAnswers {
            proposalStarted.complete(Unit)
            finishProposal.await()
            preparedInput(secondArg())
        }
        coEvery { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } coAnswers {
            proposalStarted.complete(Unit)
            finishProposal.await()
            preparedOutput(secondArg())
        }
        val pendingRequest = launch {
            if (mode == SwapMode.EXACT_INPUT) request.requestExactInput(
                amount = BigDecimal.ONE,
                address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                selectedAsset = btc,
                slippage = BigDecimal("2"),
                canNavigateToSwapQuote = { true }
            ) else request.requestExactOutput(
                amount = BigDecimal.ONE,
                address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                selectedAsset = btc,
                slippage = BigDecimal("2"),
                canNavigateToSwapQuote = { true }
            )
        }
        try {
            proposalStarted.await()
            val review: BaseNavigationCommand = NavigationCommand.Forward(listOf(SwapQuoteArgs))
            assertNull(readiness.consumeReview())
            assertEquals(emptyList(), commands)
            assertFalse(pendingRequest.isCompleted)

            advanceTimeBy(501)
            finishProposal.complete(Unit)
            pendingRequest.join()
            runCurrent()
            assertEquals(listOf(review), commands)
            assertNull(readiness.consumeReview())
            assertEquals(listOf(review), commands)
            advanceTimeBy(500)
            runCurrent()
        } finally {
            finishProposal.complete(Unit)
        }
    }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun catalogDriftWhilePreparingTheProposalRejectsSwapAndPayReview() = runTest(dispatcher) {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            var tokens = listOf(zec, btc)
            val quote = swapQuote(originAsset = zec, destinationAsset = btc, mode = mode)
            val source = mockk<SwapDataSource> {
                coEvery { getSupportedTokens() } answers { tokens }
                coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } returns quote
            }
            val cache = mockk<SwapAssetCacheProvider>(relaxed = true) { coEvery { get() } returns emptyList() }
            val repository = SwapRepositoryImpl(source, cache).also { it.scope = backgroundScope }
            repository.requestRefreshAssetsOnce()
            val request = useCase(SwapQuoteData.Success(quote), zodl(), repository)
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            coEvery { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) } coAnswers {
                started.complete(Unit)
                finish.await()
                preparedInput(secondArg())
            }
            coEvery { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } coAnswers {
                started.complete(Unit)
                finish.await()
                preparedOutput(secondArg())
            }
            val pending = launch { if (mode == SwapMode.EXACT_INPUT) request.exactInput() else request.exactOutput() }
            try {
                started.await()
                tokens = listOf(zec, btc, SwapAssetTestFixture.asset(usdPrice = null))
                repository.requestRefreshAssetsOnce()
                finish.complete(Unit)
                pending.join()
                assertEquals(null, repository.quote.value)
                assertEquals(null, repository.consumeReview())
                verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
            } finally {
                finish.complete(Unit)
            }
        }
    }

    // region requestExactInput — proposal happy + failures

    @Test
    fun exactInputZashiCreatesProposalAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            coVerify { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            assertForwardedToQuote()
        }

    @Test
    fun exactInputKeystoneCreatesProposalAndPcztAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            coVerify { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            coVerify { keystoneProposalRepository.createPCZTFromProposal(any()) }
            assertForwardedToQuote()
        }

    @Test
    fun cancellingDuringKeystonePcztPreparationClearsTheExactPreparedQuote() = runTest {
        val quote = swapQuote(originAsset = zec, destinationAsset = btc)
        val request = useCase(quote, keystone())
        val prepared = mockk<ExactInputSwapTransactionProposal> { every { this@mockk.quote } returns quote }
        val proposals = MutableStateFlow<TransactionProposal?>(null)
        every { keystoneProposalRepository.transactionProposal } returns proposals
        coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), refEq(quote), any()) } coAnswers {
            proposals.value = prepared
            prepared
        }
        val pcztStarted = CompletableDeferred<Unit>()
        coEvery { keystoneProposalRepository.createPCZTFromProposal(any()) } coAnswers {
            pcztStarted.complete(Unit)
            awaitCancellation()
        }
        val job = launch { request.exactInput() }
        pcztStarted.await()
        val publication = swapRepository.quote.value as SwapQuoteData.Success
        job.cancelAndJoin()

        verify(exactly = 1) { keystoneProposalRepository.clear(prepared) }
        verify(exactly = 1) { swapRepository.clearQuote(publication) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun cancellingWhileTheSheetBlocksReviewClearsThePreparedKeystoneQuote() = runTest {
        val quote = swapQuote(originAsset = zec, destinationAsset = btc)
        val request = useCase(quote, keystone())
        val prepared = mockk<ExactInputSwapTransactionProposal> { every { this@mockk.quote } returns quote }
        every { keystoneProposalRepository.transactionProposal } returns MutableStateFlow(prepared)
        coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), refEq(quote), any()) } returns prepared
        val waitingForSheet = CompletableDeferred<Unit>()
        val job = launch {
            request.requestExactInput(
                amount = BigDecimal.ONE,
                address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                selectedAsset = btc,
                slippage = BigDecimal("2"),
                canNavigateToSwapQuote = {
                    waitingForSheet.complete(Unit)
                    awaitCancellation()
                }
            )
        }
        waitingForSheet.await()
        val publication = swapRepository.quote.value as SwapQuoteData.Success
        coVerify(exactly = 1) { keystoneProposalRepository.createPCZTFromProposal(any()) }
        job.cancelAndJoin()

        verify(exactly = 1) { keystoneProposalRepository.clear(prepared) }
        verify(exactly = 1) { swapRepository.clearQuote(publication) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun exactInputLedgerCreatesProposalAndPcztAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            coVerify { ledgerProposalPipeline.createExactInputSwapProposal(any(), any(), any()) }
            coVerify { ledgerProposalPipeline.createPCZTFromProposal() }
            assertForwardedToQuote()
        }

    @Test
    fun exactInputZashiInsufficientFunds() =
        runBlocking {
            coEvery { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactInputKeystoneInsufficientFunds() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactInputLedgerInsufficientFundsClearsEveryRepository() =
        runBlocking {
            coEvery { ledgerProposalPipeline.createExactInputSwapProposal(any(), any(), any()) } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToInsufficientFunds()
            coVerify(exactly = 0) { ledgerProposalPipeline.clear(any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.clear(any()) }
            coVerify(exactly = 0) { zashiProposalRepository.clear(any()) }
        }

    @Test
    fun exactInputKeystoneTexUnsupported() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws
                TexUnsupportedOnKSException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToTexUnsupported()
        }

    @Test
    fun exactInputLedgerTexUnsupportedNamesTheLedgerInTheCopy() =
        runBlocking {
            coEvery { ledgerProposalPipeline.createExactInputSwapProposal(any(), any(), any()) } throws
                TexUnsupportedOnKSException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToTexUnsupported(isLedger = true)
            coVerify(exactly = 0) { ledgerProposalPipeline.clear(any()) }
        }

    @Test
    fun exactInputZashiGenericError() =
        runBlocking {
            coEvery { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            assertNavigatedToError()
        }

    @Test
    fun exactInputKeystoneGenericError() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws
                TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToError()
        }

    @Test
    fun exactInputLedgerGenericErrorClearsEveryRepository() =
        runBlocking {
            coEvery { ledgerProposalPipeline.createExactInputSwapProposal(any(), any(), any()) } throws TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToError()
            coVerify(exactly = 0) { ledgerProposalPipeline.clear(any()) }
        }

    @Test
    fun exactInputRejectsNonIntegralProposalAmount() =
        runBlocking {
            // The zatoshi conversion happens before the account branch, so it is account-independent.
            useCase(swapQuote(originAsset = zec, destinationAsset = btc, amountIn = BigDecimal("100.5")), zodl())
                .exactInput()
            assertNavigatedToError()
        }

    // endregion
    // region requestExactOutput — proposal happy + failures

    @Test
    fun exactOutputZashiCreatesProposalAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), zodl()).exactOutput()
            coVerify { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputKeystoneCreatesProposalAndPcztAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), keystone()).exactOutput()
            coVerify { keystoneProposalRepository.createExactOutputSwapProposal(any(), any(), any()) }
            coVerify { keystoneProposalRepository.createPCZTFromProposal(any()) }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputLedgerCreatesProposalAndPcztAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), ledger()).exactOutput()
            coVerify { ledgerProposalPipeline.createExactOutputSwapProposal(any(), any(), any()) }
            coVerify { ledgerProposalPipeline.createPCZTFromProposal() }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputZashiInsufficientFunds() =
        runBlocking {
            coEvery { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } throws
                InsufficientFundsException()
            useCase(exactOutputQuote(), zodl()).exactOutput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactOutputKeystoneInsufficientFunds() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } throws
                InsufficientFundsException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactOutputKeystoneTexUnsupported() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } throws
                TexUnsupportedOnKSException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToTexUnsupported()
        }

    @Test
    fun exactOutputZashiGenericError() =
        runBlocking {
            coEvery { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } throws
                TestException()
            useCase(exactOutputQuote(), zodl()).exactOutput()
            assertNavigatedToError()
        }

    @Test
    fun exactOutputKeystoneGenericError() =
        runBlocking {
            coEvery { keystoneProposalRepository.createExactOutputSwapProposal(any(), any(), any()) } throws
                TestException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToError()
        }

    @Test
    fun exactOutputRejectsNonIntegralProposalAmount() =
        runBlocking {
            useCase(exactOutputQuote(amountIn = BigDecimal("100.5")), zodl()).exactOutput()
            assertNavigatedToError()
        }

    // endregion
    // region requestFlexInputIntoZec — happy (no proposal, no account branch)

    @Test
    fun flexForwardsWithoutCreatingAProposal() =
        runBlocking {
            useCase(flexQuote()).flex()
            coVerify(exactly = 0) { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            assertForwardedToQuote()
        }

    /**
     * Flex-input quotes never reach [RequestSwapQuoteUseCase.createProposal] through the public
     * flex entry point (it never asks for one), but a Ledger account's branch still guards against
     * one arriving with `createProposal = true` by throwing - the same defensive arm proposal
     * creation has always had for Keystone and Zashi.
     */
    @Test
    fun aFlexModeQuoteOnLedgerWithProposalCreationRequestedThrowsAndClearsEveryRepository() =
        runBlocking {
            useCase(flexQuote(), ledger()).exactInput()
            assertNavigatedToError()
            coVerify(exactly = 0) { ledgerProposalPipeline.createExactInputSwapProposal(any(), any(), any()) }
            coVerify(exactly = 0) { ledgerProposalPipeline.clear(any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.clear(any()) }
            coVerify(exactly = 0) { zashiProposalRepository.clear(any()) }
        }

    @Test
    fun exactInputMismatchOpensTheMismatchSheetInsteadOfTheQuote() =
        runBlocking {
            useCase(mismatchError(SwapMode.EXACT_INPUT, SwapQuoteMismatchType.REQUESTED_AMOUNT)).exactInput()

            verify(exactly = 1) { swapRepository.clearQuote(any()) }
            verify {
                navigationRouter.forward(
                    match<SwapQuoteMismatchArgs> {
                        it.mismatchType == SwapQuoteMismatchType.REQUESTED_AMOUNT &&
                            it.mode == SwapMode.EXACT_INPUT &&
                            it.provider == "near" &&
                            it.originTokenTicker == zec.tokenTicker &&
                            it.originChainTicker == zec.chainTicker &&
                            it.destinationTokenTicker == btc.tokenTicker &&
                            it.destinationChainTicker == btc.chainTicker &&
                            it.depositAddress == "deposit-address"
                    }
                )
            }
            verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun flexInputMismatchReportsTheSelectedAssetAsTheOrigin() =
        runBlocking {
            useCase(
                mismatchError(
                    mode = SwapMode.FLEX_INPUT,
                    type = SwapQuoteMismatchType.REFUND_ADDRESS,
                    origin = btc,
                    destination = zec
                )
            ).flex()

            verify {
                navigationRouter.forward(
                    match<SwapQuoteMismatchArgs> {
                        it.mismatchType == SwapQuoteMismatchType.REFUND_ADDRESS &&
                            it.originTokenTicker == btc.tokenTicker &&
                            it.destinationTokenTicker == zec.tokenTicker
                    }
                )
            }
            verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
        }

    @Test
    fun mismatchErrorIsRetiredWhenTheFormRefusesDelivery() =
        runBlocking {
            val result = mismatchError(SwapMode.EXACT_INPUT, SwapQuoteMismatchType.SWAP_TYPE)
            useCase(result)
                .requestExactInput(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    selectedAsset = btc,
                    slippage = BigDecimal("2"),
                    canNavigateToSwapQuote = { false }
                )

            verify(exactly = 1) { swapRepository.clearQuote(result) }
            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
        }

    /**
     * Only a rejection carrying the report context opens the mismatch sheet. One without it cannot be
     * built by the repository, so reaching this would be a routing bug: the request falls back to the
     * generic quote-error path instead of the sheet, and the rejection is reported to crash monitoring.
     */
    @Test
    fun mismatchWithoutReportContextFallsBackToTheGenericQuoteError() =
        runBlocking {
            useCase(
                SwapQuoteData.Error(
                    mode = SwapMode.EXACT_INPUT,
                    exception =
                        SwapQuoteMismatchException.Rejected(
                            type = SwapQuoteMismatchType.SWAP_TYPE,
                            message = "mismatch"
                        )
                )
            ).exactInput()

            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
            verify { navigationRouter.forward(SwapQuoteArgs) }
        }

    /** A plain quote failure is surfaced by the swap screen itself, not by the mismatch sheet. */
    @Test
    fun nonMismatchQuoteErrorsStillFollowTheOldPath() =
        runBlocking {
            useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException())).exactInput()

            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
            verify { navigationRouter.forward(SwapQuoteArgs) }
        }

    // endregion
    @Test
    fun incomingQuotesUseIndependentShieldedRecipients() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.FLEX_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(true, any(), any()) } returnsMany
                listOf("shielded-first", "shielded-second")
            instance.flex()
            instance.flex()
            coVerify(exactly = 1) {
                swapRepository.requestFlexInputIntoZec(
                    amount = BigDecimal("1"),
                    refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    destinationAddress = "shielded-first",
                    originAsset = btc,
                    slippage = BigDecimal("2"),
                    owner = any(),
                )
            }
            coVerify(exactly = 1) {
                swapRepository.requestFlexInputIntoZec(
                    amount = BigDecimal("1"),
                    refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    destinationAddress = "shielded-second",
                    originAsset = btc,
                    slippage = BigDecimal("2"),
                    owner = any(),
                )
            }
        }

    @Test
    fun viewOnlyAccountCannotRequestOutgoingRefundOrProviderQuote() = runBlocking {
        val viewOnly = mockk<WalletAccount> { every { isSpendable } returns false }
        val request = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()), viewOnly)
        request.exactInput()
        request.exactOutput()

        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any()) }
    }

    @Test
    fun relockRevokesRefundRotationBeforeCallingTheProvider() = runBlocking {
        val request = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        coEvery { accountDataSource.requestNextShieldedAddress(true, any(), any()) } coAnswers {
            val permits = checkNotNull(thirdArg<(() -> Boolean)?>())
            assertTrue(permits())
            access.lock()
            access.unlock()
            assertFalse(permits())
            null
        }
        request.exactInput()

        coVerify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
    }

    @Test
    fun outgoingQuotesUseIndependentShieldedRefunds() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(true, any(), any()) } returnsMany
                listOf("refund-first", "refund-second")
            instance.exactInput()
            instance.exactInput()
            coVerify(exactly = 1) {
                swapRepository.requestExactInputQuote(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    refundAddress = "refund-first",
                    destinationAsset = btc,
                    slippage = BigDecimal("2")
                )
            }
            coVerify(exactly = 1) {
                swapRepository.requestExactInputQuote(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    refundAddress = "refund-second",
                    destinationAsset = btc,
                    slippage = BigDecimal("2")
                )
            }
        }

    @Test
    fun addressGenerationFailureNeverRequestsASwapQuote() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(true, any(), any()) } throws
                FreshShieldedAddressUnavailableException()
            instance.exactInput()
            instance.exactOutput()
            instance.flex()
            coVerify(exactly = 0) {
                swapRepository.requestExactInputQuote(any(), any(), any(), any(), any())
                swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any())
                swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
            }
            verify(exactly = 3) { navigateToError(any(), any()) }
        }

    @Test
    fun rejectedCompositionCannotReplaceTheCancellationConfirmation() = runBlocking {
        val invalid = object : SwapQuote by swapQuote(zec, btc) {
            override val provider: String = "unsupported"
        }
        useCase(invalid).requestExactInput(
            amount = BigDecimal.ONE,
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = btc,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { false }
        )

        verify(exactly = 0) { swapRepository.clearQuote(any()) }
        verify(exactly = 0) { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
        coVerify(exactly = 0) { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
    }

    // region helpers

    @Test
    fun invalidRecipientsStopEveryModeBeforeFreshAddressOrProvider() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        instance.requestExactOutput(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        instance.requestFlexInputIntoZec(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) {
            swapRepository.requestExactInputQuote(any(), any(), any(), any(), any())
            swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any())
            swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
        }
        verify(exactly = 3) {
            navigateToError(
                match<ErrorArgs.General> { it.exception.message == "Invalid swap recipient for selected asset" }, any()
            )
        }
    }

    @Test
    fun contactNetworkMismatchStopsBeforeFreshAddress() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(
            BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE, { true },
            contactNetwork = "eth"
        )
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
        assertNavigatedToError()
    }

    @Test
    fun bitcoinPaymentRequestUsesEditedOutputAmountAndNormalizedRecipient() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_OUTPUT, TestException()))
        instance.requestExactOutput(
            BigDecimal("0.75"), "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT?amount=0.5", btc, BigDecimal.ONE, { true }
        )
        coVerify {
            swapRepository.requestExactOutputQuote(
                BigDecimal("0.75"), "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "deposit", btc, BigDecimal.ONE
            )
        }
    }

    @Test
    fun bitcoinRequiredFieldAndIncompatibleAmountModesStopBeforeProvider() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_OUTPUT, TestException()))
        val request = "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT?amount=0.5"
        instance.requestExactOutput(BigDecimal.ONE, "$request&req-unsupported=1", btc, BigDecimal.ONE, { true })
        instance.requestExactInput(BigDecimal.ONE, request, btc, BigDecimal.ONE, { true })
        instance.requestFlexInputIntoZec(BigDecimal.ONE, request, btc, BigDecimal.ONE, { true })
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) {
            swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any())
            swapRepository.requestExactInputQuote(any(), any(), any(), any(), any())
            swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun paymentUriIsNormalizedBeforeQuoteRequest() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(
            BigDecimal.ONE, " bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT ", btc, BigDecimal.ONE, { true }
        )
        coVerify {
            swapRepository.requestExactInputQuote(
                BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "deposit", btc, BigDecimal.ONE
            )
        }
    }

    @Test
    fun proposalCancellationPropagatesWithoutErrorNavigation() = runBlocking {
        coEvery { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) } throws
            CancellationException()
        val instance = useCase(swapQuote(zec, btc))
        assertFailsWith<CancellationException> { instance.exactInput() }
        verify(exactly = 0) { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun invalidZcashSdkRecipientStopsBeforeFreshAddressOrQuote() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        coEvery { synchronizer.validateAddress(any()) } returns AddressType.Invalid("private native reason")
        val recipient =
            "u1l8xunezsvhq8fgzfl7404m450nwnd76zshscn6nfys7vyz2ywyh4cc5daaq0c7q2su5lqfh23sp7fkf3kt27ve" +
                "5948mzpfdvckzaect2jtte308mkwlycj2u0eac077wu70vqcetkxf"
        instance.requestExactInput(BigDecimal.ONE, recipient, zec, BigDecimal.ONE, { true })
        coVerify(exactly = 1) { synchronizer.validateAddress(recipient) }
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any(), any(), any()) }
        coVerify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) }
        assertNavigatedToError()
    }

    private fun mismatchError(
        mode: SwapMode,
        type: SwapQuoteMismatchType,
        origin: SwapAsset = zec,
        destination: SwapAsset = btc
    ) = SwapQuoteData.Error(
        mode = mode,
        exception =
            SwapQuoteMismatchException.Reported(
                type = type,
                message = "mismatch",
                depositAddress = "deposit-address",
                provider = "near",
                originAsset = origin,
                destinationAsset = destination
            )
    )

    private fun assertForwardedToQuote() {
        verify { navigationRouter.forward(SwapQuoteArgs) }
        verify(exactly = 0) { navigateToError(any(), any()) }
    }

    private fun assertNavigatedToError() {
        verify { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    private fun assertNavigatedToInsufficientFunds() {
        verify { navigationRouter.forward(InsufficientFundsArgs) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    private fun assertNavigatedToTexUnsupported(isLedger: Boolean = false) {
        verify { navigationRouter.forward(TEXUnsupportedArgs(isLedger = isLedger)) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun providerDelayCannotBindAnOutgoingRefundToOneAccountAndDebitAnother() = runTest {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val first = EditAccountFixtures.zodl()
            val second = EditAccountFixtures.keystone()
            var account: WalletAccount = first
            val quote = swapQuote(originAsset = zec, destinationAsset = btc, mode = mode)
            val request = useCase(quote, first)
            coEvery { accountDataSource.getSelectedAccount() } answers { account }
            val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(first))
            every { accountDataSource.allAccounts } returns accounts
            val result = MutableStateFlow<SwapQuoteData?>(SwapQuoteData.Loading)
            every { swapRepository.quote } returns result
            val entered = CompletableDeferred<Unit>()
            coEvery { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any()) } answers {
                entered.complete(Unit)
            }
            coEvery { swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any()) } answers {
                entered.complete(Unit)
            }
            val job = launch {
                if (mode == SwapMode.EXACT_INPUT) request.exactInput() else request.exactOutput()
            }

            entered.await()
            account = second
            accounts.value = listOf(second)
            result.value = SwapQuoteData.Success(quote)
            job.join()

            coVerify { accountDataSource.requestNextShieldedAddress(true, first, any()) }
            coVerify(exactly = 0) { zashiProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.createExactInputSwapProposal(any(), any(), any()) }
            coVerify(exactly = 0) { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), any()) }
            coVerify(exactly = 0) { keystoneProposalRepository.createExactOutputSwapProposal(any(), any(), any()) }
        }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun crossPayCannotOpenReviewWhenTheSelectionIsLoadingAfterDismissal() = runTest {
        val account = zodl()
        val quote = swapQuote(originAsset = zec, destinationAsset = btc, mode = SwapMode.EXACT_OUTPUT)
        val request = useCase(quote, account)
        val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(account))
        every { accountDataSource.allAccounts } returns accounts
        coEvery { zashiProposalRepository.createExactOutputSwapProposal(any(), any(), account) } returns
            preparedOutput(quote)
        val waiting = CompletableDeferred<Unit>()
        val dismissed = CompletableDeferred<Unit>()
        val job = launch {
            request.requestExactOutput(
                amount = BigDecimal.ONE,
                address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                selectedAsset = btc,
                slippage = BigDecimal("2"),
                canNavigateToSwapQuote = {
                    waiting.complete(Unit)
                    dismissed.await()
                    true
                },
            )
        }
        waiting.await()
        accounts.value = null
        dismissed.complete(Unit)
        job.join()

        verify(exactly = 0) { swapRepository.markReviewReady(any()) }
        verify(exactly = 0) { zashiProposalRepository.clear(any()) }
        assertNavigatedToError()
    }

    private fun zodl(): WalletAccount = mockk<ZodlAccount> {
        every { isSpendable } returns true
        every { isSelected } returns true
    }

    private fun keystone(): WalletAccount = mockk<KeystoneAccount> {
        every { isSpendable } returns true
        every { isSelected } returns true
    }

    private fun ledger(): WalletAccount = mockk<LedgerAccount> {
        every { isSpendable } returns true
        every { isSelected } returns true
    }

    private suspend fun RequestSwapQuoteUseCase.exactInput(selectedAsset: SwapAsset = btc) =
        requestExactInput(
            amount = BigDecimal("1"),
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { true }
        )

    private suspend fun RequestSwapQuoteUseCase.exactOutput(selectedAsset: SwapAsset = btc) =
        requestExactOutput(
            amount = BigDecimal("1"),
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { true }
        )

    private suspend fun RequestSwapQuoteUseCase.flex(selectedAsset: SwapAsset = btc) =
        requestFlexInputIntoZec(
            amount = BigDecimal("1"),
            refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { true }
        )

    private suspend fun useCase(
        swapQuote: SwapQuote,
        selectedAccount: WalletAccount = zodl()
    ): RequestSwapQuoteUseCase = useCase(SwapQuoteData.Success(swapQuote), selectedAccount)

    private suspend fun useCase(
        quoteData: SwapQuoteData,
        selectedAccount: WalletAccount = zodl(),
        repository: SwapRepository = swapRepository,
        wallet: WalletWriteAccess = WalletWriteAccess(),
    ): RequestSwapQuoteUseCase {
        every { swapRepository.quote } returns MutableStateFlow(quoteData)
        every { swapRepository.markReviewReady(any()) } returns true
        every { swapRepository.consumeReview(any()) } returns quoteData
        every { swapRepository.assets } returns
            MutableStateFlow(SwapAssetsData(data = listOf(btc), zecAsset = zec))

        val shieldedAddress = "deposit"
        coEvery { synchronizer.validateAddress(any()) } returns AddressType.Unified
        val synchronizerProvider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns this@RequestSwapQuoteUseCaseTest.synchronizer
        }
        coEvery {
            accountDataSource.requestNextShieldedAddress(true, any(), any())
        } returns shieldedAddress
        coEvery { accountDataSource.getSelectedAccount() } returns selectedAccount
        every { accountDataSource.allAccounts } returns MutableStateFlow(listOf(selectedAccount))
        coEvery { accountDataSource.confirmSelection(any()) } coAnswers {
            val original = firstArg<WalletAccount>()
            ConfirmedAccountSelection(
                {
                    accountDataSource.allAccounts.value?.firstOrNull() === original
                },
                { true },
            )
        }
        return RequestSwapQuoteUseCase(
            navigationRouter = navigationRouter,
            navigateToErrorUseCase = navigateToError,
            swapRepository = repository,
            zashiProposalRepository = zashiProposalRepository,
            keystoneProposalRepository = keystoneProposalRepository,
            ledgerProposalPipeline = ledgerProposalPipeline,
            accountDataSource = accountDataSource,
            synchronizerProvider = synchronizerProvider,
            appAccessSession = access,
            walletWriteAccess = wallet,
        )
    }

    private fun preparedInput(offered: SwapQuote): ExactInputSwapTransactionProposal =
        mockk { every { quote } returns offered }

    private fun preparedOutput(offered: SwapQuote): ExactOutputSwapTransactionProposal =
        mockk { every { quote } returns offered }

    /** A valid exact-input quote (ZEC -> btc) unless overridden to trip a specific check. */
    @Suppress("LongParameterList")
    private fun swapQuote(
        originAsset: SwapAsset,
        destinationAsset: SwapAsset,
        amountInFormatted: BigDecimal = BigDecimal("1"),
        amountOutFormatted: BigDecimal = BigDecimal("1"),
        amountIn: BigDecimal = BigDecimal("100"),
        mode: SwapMode = SwapMode.EXACT_INPUT,
        depositAddress: String = "deposit",
        destinationAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        refundAddress: String = "deposit"
    ): SwapQuote =
        // A hand-written fake, not a mock: mockk hangs when a stubbed member returns a @JvmInline
        // value class, and every SwapAddress implementation (DynamicSwapAddress, ...) is one.
        FakeSwapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            mode = mode,
            amountIn = amountIn,
            amountInFormatted = amountInFormatted,
            amountOutFormatted = amountOutFormatted,
            depositAddress = depositAddress,
            destinationAddress = destinationAddress,
            refundAddress = refundAddress
        )

    /** A valid exact-output quote (ZEC -> btc, EXACT_OUTPUT mode). */
    private fun exactOutputQuote(
        originAsset: SwapAsset = zec,
        destinationAsset: SwapAsset = btc,
        amountOutFormatted: BigDecimal = BigDecimal("1"),
        amountIn: BigDecimal = BigDecimal("100"),
        destinationAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        refundAddress: String = "deposit"
    ): SwapQuote =
        swapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            amountOutFormatted = amountOutFormatted,
            amountIn = amountIn,
            mode = SwapMode.EXACT_OUTPUT,
            destinationAddress = destinationAddress,
            refundAddress = refundAddress
        )

    /** A valid flex-input quote (btc -> ZEC): selected asset is the origin, ZEC is the destination. */
    private fun flexQuote(
        originAsset: SwapAsset = btc,
        destinationAsset: SwapAsset = zec,
        amountInFormatted: BigDecimal = BigDecimal("1"),
        refundAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        destinationAddress: String = "deposit"
    ): SwapQuote =
        swapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            amountInFormatted = amountInFormatted,
            mode = SwapMode.FLEX_INPUT,
            refundAddress = refundAddress,
            destinationAddress = destinationAddress
        )

    private class TestException : Exception()

    // endregion
}
