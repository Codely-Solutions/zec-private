package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.WalletAddress

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.provider.WalletTransportUnavailableBeforeSubmission
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * [SubmitProposalUseCase] is gated by a biometric prompt and then branches on account type:
 * - a failed/cancelled biometric does nothing;
 * - Keystone accounts navigate to the PCZT signing flow (no clear, no submit here);
 * - Zashi accounts consume the reviewed swap quote, submit the proposal off-thread, then navigate to progress.
 *
 * An accepted Zashi swap submission kicks off [ProcessSwapTransactionUseCase]. The off-thread submit always clears
 * the send prefill (even when it throws).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SubmitProposalUseCaseTest {
    @Test
    fun biometricsFailureDoesNothing() =
        runTest {
            val fx = useCase()
            coEvery { fx.biometricRepository.requestBiometrics(any()) } throws BiometricsFailureException()

            fx.useCase(null)

            coVerify(exactly = 0) { fx.accountDataSource.getSelectedAccount() }
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun biometricsCancellationDoesNothing() =
        runTest {
            val fx = useCase()
            coEvery { fx.biometricRepository.requestBiometrics(any()) } throws BiometricsCancelledException()

            fx.useCase(null)

            coVerify(exactly = 0) { fx.accountDataSource.getSelectedAccount() }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun keystoneSwapApprovalRetainsTheExactProposalForSigning() =
        runTest {
            val fx = useCase()
            val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
            fx.givenKeystone(proposal)

            fx.submitReviewed(proposal)

            verify(exactly = 1) { fx.navigationRouter.replace(SignKeystoneTransactionArgs) }
            coVerifyOrder {
                fx.keystoneProposalRepository.approveForSigning(proposal, any(), any())
                fx.navigationRouter.replace(SignKeystoneTransactionArgs)
            }
            // Keystone defers submission to the PCZT flow — nothing is cleared, submitted, processed,
            // or prefill-cleared on this path.
            verify(exactly = 0) { fx.swapRepository.clear() }
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
            coVerify(exactly = 0) { fx.keystoneProposalRepository.submit() }
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 0) { fx.prefillSend.clearThrough(any()) }
        }

    @Test
    fun keystoneNonSwapProposalNavigatesWithoutTouchingHistory() =
        runTest {
            val fx = useCase()
            val proposal = mockk<TransactionProposal>()
            fx.givenKeystone(proposal)

            fx.submitReviewed(proposal)

            verify(exactly = 1) { fx.navigationRouter.replace(SignKeystoneTransactionArgs) }
            coVerify(exactly = 0) { fx.keystoneProposalRepository.submit() }
        }

    @Test
    fun ledgerProposalOpensTheSignSheetWithoutSubmittingOrClearingSwapState() =
        runTest {
            val fx = useCase()
            val proposal = mockk<TransactionProposal>()
            fx.givenLedger(proposal)

            fx.submitReviewed(proposal)

            verify(exactly = 1) { fx.ledgerNavigator.forwardToSign(null, any()) }
            verify(exactly = 0) { fx.swapRepository.clear() }
            verify(exactly = 0) { fx.prefillSend.clearThrough(any()) }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun zashiSwapProposalClearsSubmitsProcessesAndNavigates() =
        runTest {
            val fx = useCase()
            val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
            val submitResult = mockk<SubmitResult>(relaxed = true)
            fx.givenZashi(proposal, submitResult)

            fx.submitReviewed(proposal)

            verify(exactly = 1) { fx.swapRepository.clearIfCurrent(any()) }
            coVerify(exactly = 1) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
            coVerify(exactly = 1) { fx.processSwapTransaction(proposal, submitResult) }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
            verify(exactly = 1) { fx.prefillSend.clearThrough(any()) }
            // Swap state is cleared before submitting, and navigation happens after submit is kicked off.
            coVerifyOrder {
                fx.swapRepository.clearIfCurrent(any())
                fx.zashiProposalRepository.submit(proposal, any(), any())
                fx.navigationRouter.replace(TransactionProgressArgs)
            }
        }

    @Test
    fun zashiNonSwapProposalSubmitsWithoutProcessingSwap() =
        runTest {
            val fx = useCase()
            val proposal = mockk<TransactionProposal>()
            fx.givenZashi(proposal)

            val unrelated = SwapQuoteData.Success(swapProposal(tokenTicker = "eth", chainTicker = "eth").quote)
            fx.publication.value = unrelated

            fx.useCase(proposal)

            verify(exactly = 0) { fx.swapRepository.clear() }
            verify(exactly = 0) { fx.swapRepository.clearIfCurrent(any()) }
            assertTrue(fx.publication.value === unrelated)
            coVerify(exactly = 1) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
            verify(exactly = 1) { fx.prefillSend.clearThrough(any()) }
        }

    @Test
    fun replacementAtQuoteConsumptionPreventsSoftwareSubmission() = runTest {
        val fx = useCase()
        val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
        fx.givenZashi(proposal)
        val reviewed = fx.authorized(SwapQuoteData.Success(proposal.quote), proposal)
        val replacement = SwapQuoteData.Success(proposal.quote, elapsedRealtime = { 7L })
        fx.publication.value = reviewed
        every { fx.swapRepository.clearIfCurrent(refEq(reviewed)) } answers {
            fx.publication.value = replacement
            false
        }

        fx.useCase(proposal, reviewed)

        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
        verify(exactly = 0) { fx.navigationRouter.replace(TransactionProgressArgs) }
        assertTrue(fx.publication.value === replacement)
    }

    @Test
    fun zashiSubmitFailureStillClearsPrefillAndStillNavigates() =
        runTest {
            val fx = useCase()
            val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
            fx.givenZashi(proposal)
            coEvery { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) } throws
                RuntimeException("boom")

            fx.submitReviewed(proposal)

            // The submit failure is swallowed: no swap processing, but the prefill is still cleared
            // (finally) and navigation to progress happens regardless of the async outcome.
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 1) { fx.prefillSend.clearThrough(any()) }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
        }

    @Test
    fun replacementDuringAuthenticationCannotFundAnUnreviewedSwap() = runTest {
        val fx = useCase()
        val reviewed = swapProposal("eth", "eth")
        val replacement = swapProposal("btc", "btc")
        fx.givenZashi(reviewed)
        coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
            fx.givenZashi(replacement)
        }
        fx.submitReviewed(reviewed)
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
        verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
    }

    @Test
    fun clearedReviewDuringAuthenticationRejectsWithoutWaitingForAnotherProposal() = runTest {
        val fx = useCase()
        val reviewed = swapProposal("eth", "eth")
        val next = swapProposal("btc", "btc")
        val authenticationStarted = CompletableDeferred<Unit>()
        val completeAuthentication = CompletableDeferred<Unit>()
        fx.givenZashi(reviewed)
        coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
            authenticationStarted.complete(Unit)
            completeAuthentication.await()
        }

        val approval = launch { fx.submitReviewed(reviewed) }
        authenticationStarted.await()
        fx.zashiProposal.value = null
        completeAuthentication.complete(Unit)
        withTimeout(1.seconds) { approval.join() }

        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
        verify(exactly = 1) { fx.navigateToError(any()) }

        fx.givenZashi(next)
        fx.submitReviewed(next)
        coVerify(exactly = 1) { fx.zashiProposalRepository.submit(next, any(), any()) }
    }

    @Test
    fun ledgerSwapCanBeApprovedAgainAfterLeavingTheSignSheetBeforeFunding() = runTest {
        val fx = useCase()
        val proposal = swapProposal("eth", "eth")
        fx.givenLedger(proposal)
        val publication = fx.authorized(SwapQuoteData.Success(proposal.quote), proposal)
        fx.publication.value = publication

        fx.useCase(proposal, publication)
        fx.useCase(proposal, publication)

        verify(exactly = 2) {
            fx.ledgerProposalPipeline.approveForSigning(proposal, refEq(publication), any())
        }
        verify(exactly = 2) { fx.ledgerNavigator.forwardToSign(null, any()) }
        coVerify(exactly = 0) { fx.processSwapTransaction.submitReservedFunding(any(), any(), any()) }
        coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
    }

    @Test
    fun swapSubmissionRequiresTheReviewedProposal() = runTest {
        val fx = useCase()
        fx.givenZashi(swapProposal("eth", "eth"))
        fx.useCase(null)
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
    }

    @Test
    fun replacedQuoteCannotStartAuthenticationFromTheOldPayAction() = runTest {
        val fx = useCase()
        val proposal = swapProposal("eth", "eth")
        fx.givenZashi(proposal)
        val reviewed = fx.authorized(SwapQuoteData.Success(proposal.quote), proposal)
        fx.publication.value = reviewed
        val pay: suspend () -> Unit = { fx.useCase(proposal, reviewed) }

        val replacement = swapProposal("btc", "btc")
        fx.givenZashi(replacement)
        val replacementReview = fx.authorized(SwapQuoteData.Success(replacement.quote), replacement)
        fx.publication.value = replacementReview
        pay()

        coVerify(exactly = 0) { fx.biometricRepository.requestBiometrics(any()) }
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), any(), any()) }
        fx.useCase(replacement, replacementReview)
        coVerify(exactly = 1) { fx.zashiProposalRepository.submit(replacement, refEq(replacementReview), any()) }
    }

    @Test
    fun elapsedQuoteCannotStartAuthenticationFromTheOldPayAction() = runTest {
        val fx = useCase()
        val proposal = swapProposal("eth", "eth")
        fx.givenZashi(proposal)
        val wall = Instant.parse("2099-12-31T23:59:59Z")
        val clock = object : kotlin.time.Clock { override fun now() = wall }
        var elapsed = 10_000L
        every { proposal.quote.deadline } returns Instant.parse("2100-01-01T00:00:00Z")
        val reviewed = fx.authorized(
            SwapQuoteData.Success(proposal.quote, fundingClock = clock, elapsedRealtime = { elapsed }), proposal,
        )
        fx.publication.value = reviewed
        val pay: suspend () -> Unit = { fx.useCase(proposal, reviewed) }

        assertTrue(reviewed.canFund())
        elapsed = 11_000L
        pay()

        coVerify(exactly = 0) { fx.biometricRepository.requestBiometrics(any()) }
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), any(), any()) }
    }

    @Test
    fun expirationDuringAuthenticationCannotStartFunding() = runTest {
        val fx = useCase()
        val proposal = swapProposal("eth", "eth")
        fx.givenZashi(proposal)
        var wall = Instant.parse("2099-12-31T23:59:59Z")
        val clock = object : kotlin.time.Clock { override fun now() = wall }
        var elapsed = 10_000L
        every { proposal.quote.deadline } returns Instant.parse("2100-01-01T00:00:00Z")
        val publication = fx.authorized(
            SwapQuoteData.Success(proposal.quote, fundingClock = clock, elapsedRealtime = { elapsed }), proposal,
        )
        fx.publication.value = publication
        assertTrue(publication.canFund())
        coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
            wall -= 2.seconds
            elapsed = 11_000L
        }
        fx.useCase(proposal, publication)
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
    }

    @Test
    fun outgoingApprovalRefusesAProposalForAnotherAccountAfterAuthentication() = runTest {
        val fx = useCase()
        val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
        fx.givenZashi(proposal)
        coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
            every { proposal.fundingAccount } returns EditAccountFixtures.keystone()
        }

        fx.submitReviewed(proposal)

        verify(exactly = 1) { fx.navigateToError(any(), any()) }
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
        verify(exactly = 0) { fx.navigationRouter.replace(TransactionProgressArgs) }
    }

    @Test
    fun anAuthenticatedReviewCoveredDuringAccountLookupCannotStartSubmission() = runTest {
        val fx = useCase()
        val proposal = mockk<TransactionProposal>()
        val account = EditAccountFixtures.zodl()
        val active = MutableStateFlow(ActiveNavigationEntry("review", null))
        every { fx.navigationRouter.activeEntry } returns active
        every { fx.accountDataSource.allAccounts } returns MutableStateFlow(listOf(account))
        fx.givenZashi(proposal)
        val lookupStarted = CompletableDeferred<Unit>()
        val finishLookup = CompletableDeferred<Unit>()
        coEvery { fx.accountDataSource.getSelectedAccount() } coAnswers {
            lookupStarted.complete(Unit)
            finishLookup.await()
            account
        }
        val approval = launch { fx.useCase(proposal, sourceEntryId = "review") }
        lookupStarted.await()
        active.value = ActiveNavigationEntry("scanner", null)
        finishLookup.complete(Unit)
        approval.join()

        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), matchNullable { true }, any()) }
        verify(exactly = 0) { fx.swapRepository.clear() }
        active.value = ActiveNavigationEntry("review", null)
        fx.useCase(proposal, sourceEntryId = "review")
        coVerify(exactly = 1) { fx.zashiProposalRepository.submit(proposal, null, any()) }
    }

    @Test
    fun aSoftwareMigrationWaitsForAuthenticationAndRequiresItsResumedProgressAtSdkEntry() = runTest {
        for ((foreground, correctProgress) in listOf(true to true, false to true, true to false)) {
            val fx = useCase(withProgress = true)
            val proposal = MigrationSweepTransactionProposal(mockk())
            fx.givenZashi(proposal)
            val pending = PendingNavigation()
            val review = ActiveNavigationEntry("review", null)
            val active = MutableStateFlow(review)
            every { fx.navigationRouter.activeEntry } returns active
            every { fx.navigationRouter.pendingNavigation } returns pending
            coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
                active.value = review.copy(hostResumed = false)
            }
            val keyReady = CompletableDeferred<Unit>()
            var entered = 0
            coEvery { fx.zashiProposalRepository.submit(proposal, null, any()) } coAnswers {
                keyReady.await()
                thirdArg<() -> Unit>().invoke()
                entered++
                mockk()
            }
            val approval = launch { fx.useCase(proposal, sourceEntryId = review.id) }
            runCurrent()
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit(proposal, null, any()) }

            active.value = review
            approval.join()
            val command = assertNotNull(pending.commands.value[review.id])
            val replacement = assertIs<NavigationCommand.Replace>(command.buildCommand())
            val progress = assertIs<BoundTransactionProgressArgs>(replacement.routes.single())
            active.value = ActiveNavigationEntry(
                "progress", null, hostResumed = foreground,
                submissionProgressId = if (correctProgress) progress.submissionId else "unrelated",
            )
            keyReady.complete(Unit)
            runCurrent()
            assertEquals(if (foreground && correctProgress) 1 else 0, entered)
        }
    }

    @Test
    fun aTransportRefusalEndsTheProgressForItsOriginalProposal() = runTest {
        val fx = useCase(withProgress = true)
        val proposal = mockk<TransactionProposal>()
        fx.givenZashi(proposal)
        val error = WalletTransportUnavailableBeforeSubmission()
        coEvery { fx.zashiProposalRepository.submit(proposal, null, any()) } throws error
        val active = ActiveNavigationEntry("review", null)
        val pending = PendingNavigation()
        every { fx.navigationRouter.activeEntry } returns MutableStateFlow(active)
        every { fx.navigationRouter.pendingNavigation } returns pending
        val account = fx.accountDataSource.getSelectedAccount()
        every { fx.accountDataSource.allAccounts } returns MutableStateFlow(listOf(account))

        fx.useCase(proposal, sourceEntryId = active.id)
        runCurrent()
        val command = assertNotNull(pending.commands.value[active.id])
        val navigation = assertIs<NavigationCommand.Replace>(command.buildCommand())
        val route = assertIs<BoundTransactionProgressArgs>(navigation.routes.single())
        val result = assertNotNull(fx.progress).observe(route.submissionId).first()
        assertEquals(proposal to SubmitProposalState.Result(SubmitResult.Error(error)), result)
    }

    @Test
    fun anAdmittedSubmissionRetainsItsOriginalAppAccessUntilTheFirstSendBoundary() = runTest {
        val fx = useCase()
        val proposal = mockk<TransactionProposal>()
        fx.givenZashi(proposal)
        val captured = CompletableDeferred<() -> Unit>()
        coEvery { fx.zashiProposalRepository.submit(proposal, null, any()) } coAnswers {
            captured.complete(thirdArg())
            mockk(relaxed = true)
        }

        fx.useCase(proposal)
        val verifyScope = captured.await()
        verifyScope()
        fx.access.lock()
        fx.access.unlock()
        assertFailsWith<IllegalStateException> { verifyScope() }
    }

    @Test
    fun aSelectionRevokedAfterApprovalBlocksTheNativeSendWithStaleRows() = runTest {
        val fx = useCase()
        val proposal = mockk<TransactionProposal>()
        fx.givenZashi(proposal)
        var current = true
        val selection = ConfirmedAccountSelection({ current }, { true })
        coEvery { fx.accountDataSource.confirmSelection(any()) } returns selection
        val admission = CompletableDeferred<() -> Unit>()
        coEvery { fx.zashiProposalRepository.submit(proposal, null, any()) } coAnswers {
            admission.complete(thirdArg())
            mockk(relaxed = true)
        }
        fx.useCase(proposal)

        val reviewed = admission.await()
        reviewed()
        current = false
        assertFailsWith<IllegalStateException> { reviewed() }
    }

    @Test
    fun approvalCannotReplaceTheOriginalReviewEngineWhileAuthenticationIsPending() = runTest {
        val fx = useCase()
        val proposal = mockk<TransactionProposal>()
        fx.givenZashi(proposal)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { fx.biometricRepository.requestBiometrics(any()) } coAnswers {
            started.complete(Unit)
            finish.await()
        }
        var originalEngineCurrent = true
        val approval = launch { fx.useCase(proposal, permitsReview = { originalEngineCurrent }) }
        started.await()
        originalEngineCurrent = false
        finish.complete(Unit)
        approval.join()

        coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), any(), any()) }
    }

    @Test
    fun anOldOutgoingSwapReviewCannotAuthenticateAfterRelockEvenWithTheSameProposal() = runTest {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val fx = useCase()
            val proposal = swapProposal("eth", "eth")
            fx.givenZashi(proposal)
            val quote = proposal.quote
            every { quote.mode } returns mode
            val reviewed = fx.authorized(SwapQuoteData.Success(quote), proposal)
            fx.publication.value = reviewed
            val approve: suspend () -> Unit = { fx.useCase(proposal, reviewed) }

            fx.access.lock()
            fx.access.unlock()
            approve()

            coVerify(exactly = 0) { fx.biometricRepository.requestBiometrics(any()) }
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit(any(), any(), any()) }
        }
    }

    private suspend fun swapProposal(
        tokenTicker: String,
        chainTicker: String
    ): SwapTransactionProposal {
        val address = WalletAddress.Unified.new("deposit-address")
        return mockk {
            every { destination } returns address
            every { quote } returns
                mockk {
                    every { destinationAsset } returns
                        SwapAssetTestFixture.asset(tokenTicker = tokenTicker, chainTicker = chainTicker)
                    every { deadline } returns kotlin.time.Instant.fromEpochMilliseconds(Long.MAX_VALUE)
                }
        }
    }

    private fun Fixtures.givenKeystone(proposal: TransactionProposal) {
        val account = EditAccountFixtures.keystone()
        coEvery { accountDataSource.getSelectedAccount() } returns account
        if (proposal is SwapTransactionProposal) every { proposal.fundingAccount } returns account
        every { keystoneProposalRepository.transactionProposal } returns MutableStateFlow(proposal)
    }

    private fun Fixtures.givenLedger(proposal: TransactionProposal) {
        val account = EditAccountFixtures.ledger()
        coEvery { accountDataSource.getSelectedAccount() } returns account
        if (proposal is SwapTransactionProposal) every { proposal.fundingAccount } returns account
        every { ledgerProposalPipeline.transactionProposal } returns MutableStateFlow(proposal)
    }

    private fun Fixtures.givenZashi(
        proposal: TransactionProposal,
        submitResult: SubmitResult = mockk(relaxed = true)
    ) {
        val account = EditAccountFixtures.zodl()
        coEvery { accountDataSource.getSelectedAccount() } returns account
        if (proposal is SwapTransactionProposal) every { proposal.fundingAccount } returns account
        zashiProposal.value = proposal
        coEvery { zashiProposalRepository.submit(proposal, matchNullable { true }, any()) } returns submitResult
    }

    /** Builds the use case with the off-thread submit scope pinned to the test scheduler. */
    private fun TestScope.useCase(withProgress: Boolean = false): Fixtures {
        val fx = Fixtures(withProgress)
        // The use case launches submission on its own scope; run it eagerly on the test scheduler.
        fx.useCase.scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        return fx
    }

    private class Fixtures(withProgress: Boolean) {
        val zashiProposal = MutableStateFlow<TransactionProposal?>(null)
        val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true) {
            every { transactionProposal } returns zashiProposal
        }
        val navigationRouter = mockk<NavigationRouter>(relaxed = true)
        val accountDataSource = mockk<AccountDataSource>(relaxed = true) {
            coEvery { confirmSelection(any()) } returns ConfirmedAccountSelection({ true }, { true })
        }
        val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
        val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
        val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)
        val biometricRepository = mockk<BiometricRepository>(relaxed = true)
        val publication = MutableStateFlow<SwapQuoteData?>(null)
        val swapRepository = mockk<SwapRepository>(relaxed = true) {
            every { quote } returns publication
            every { clearIfCurrent(any()) } answers { publication.compareAndSet(firstArg(), null) }
        }

        suspend fun submitReviewed(proposal: TransactionProposal) {
            val reviewed = (proposal as? SwapTransactionProposal)?.let {
                authorized(SwapQuoteData.Success(it.quote), it)
            }
            publication.value = reviewed
            useCase(proposal, reviewed)
        }

        fun authorized(publication: SwapQuoteData.Success, proposal: SwapTransactionProposal): SwapQuoteData.Success {
            val originalGrant = access.grant.value
            return publication.also { it.bindLocalFunding(proposal) { access.permits(originalGrant) } }
        }

        val processSwapTransaction = mockk<ProcessSwapTransactionUseCase>(relaxed = true)
        val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)
        val prefillSend = mockk<PrefillSendUseCase>(relaxed = true)
        val access = AppAccessSession().apply { unlock() }
        private val wallet = WalletWriteAccess()
        val progress = if (withProgress) SubmissionProgressStore(accountDataSource, wallet) else null
        val useCase =
            SubmitProposalUseCase(
                navigationRouter = navigationRouter,
                accountDataSource = accountDataSource,
                zashiProposalRepository = zashiProposalRepository,
                keystoneProposalRepository = keystoneProposalRepository,
                ledgerProposalPipeline = ledgerProposalPipeline,
                ledgerNavigator = ledgerNavigator,
                biometricRepository = biometricRepository,
                swapRepository = swapRepository,
                processSwapTransaction = processSwapTransaction,
                prefillSend = prefillSend,
                navigateToError = navigateToError,
                appAccess = access,
                wallet = wallet,
                submissionProgress = progress,
            )
    }

}
