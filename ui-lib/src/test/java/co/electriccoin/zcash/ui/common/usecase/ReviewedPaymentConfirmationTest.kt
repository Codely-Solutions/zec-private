package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.BoundKeystoneSignArgs
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.screen.reviewtransaction.PublicInputWarning
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewedPaymentConfirmationTest {
    @Test
    fun migrationQueueReleasesCompletedPaymentsAndKeepsProgressAcrossFailureAndCancellation() = runBlocking {
        val account = EditAccountFixtures.zodl()
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(account))
            every { selectionRevision } returns 1L
            every { selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        }
        val store = SubmissionProgressStore(accounts, WalletWriteAccess())
        val queue = QueueReviewedPaymentUseCase(store, mockk(), mockk())
        val software = ZashiProposalRepositoryImpl(accounts, mockk(), mockk())
        for (error in listOf(null, IllegalStateException(), CancellationException())) {
            val finished = CompletableDeferred<Unit>()
            software.setMigrationSweepProposal(mockk(), Zatoshi(1))
            val proposal = requireNotNull(software.transactionProposal.value)
            val route = queue.queue(proposal, account, null, { true }, onFinished = {
                software.clear(proposal)
                finished.complete(Unit)
            }) {
                if (error != null) throw error
                SubmitResult.Success(listOf("synthetic"))
            }
            withTimeout(5_000) { finished.await() }
            assertNull(software.transactionProposal.value)
            val (shown, state) = store.observe(requireNotNull(route).submissionId).first()
            assertTrue(shown === proposal)
            val result = assertIs<SubmitProposalState.Result>(state).submitResult
            if (error == null) assertIs<SubmitResult.Success>(result)
            else assertTrue(assertIs<SubmitResult.Error>(result).cause === error)
        }
    }

    @Test
    fun approvedReviewQueuesOnlyTheDisplayedAccountAndProposal() = runTest {
        val fixture = Fixture()
        val originalDraft = fixture.prefill.request("original", null, PrefillSendData.FromAddressScan("original"))
        val later = PrefillSendData.FromAddressScan("later")
        val laterDraft = fixture.prefill.request("later", null, later)
        fixture.attachPrefill(originalDraft)
        fixture.approve()
        val navigation = assertIs<NavigationCommand.Replace>(fixture.deliver())
        assertEquals(listOf(BoundTransactionProgressArgs("original-payment")), navigation.routes)
        assertTrue(originalDraft.isCancelled)
        try {
            val delivered = withContext(Dispatchers.Default) {
                withTimeout(5_000) { fixture.prefill.observe("later", null).first().data }
            }
            assertEquals(later, delivered)
        } finally {
            laterDraft.cancel()
        }

        val finished = slot<() -> Unit>()
        verify(exactly = 1) {
            fixture.payments.queue(
                refEq(fixture.proposal), refEq(fixture.account), null, any(), capture(finished), any()
            )
        }
        verify(exactly = 0) { fixture.software.clear(any()) }
        finished.captured()
        verify(exactly = 1) { fixture.software.clear(refEq(fixture.proposal)) }
    }

    @Test
    fun changingTheAccountDuringAuthenticationPreventsSubmission() = runTest {
        val fixture = Fixture()
        coEvery { fixture.biometrics.requestBiometrics(any()) } coAnswers { fixture.sameOwner = false }

        fixture.approve()

        assertNull(fixture.deliver())
        verify(exactly = 0) { fixture.payments.queue(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun replacingTheProposalAfterAuthenticationPreventsSubmission() = runTest {
        val fixture = Fixture()
        fixture.approve()
        every { fixture.preparation.isPublished(fixture.account, fixture.proposal) } returns false

        assertNull(fixture.deliver())
        verify(exactly = 0) { fixture.payments.queue(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun anActionFromAnEndedVisitCannotRequestAuthentication() = runTest {
        val fixture = Fixture()
        fixture.visit.end()

        fixture.approve()

        coVerify(exactly = 0) { fixture.biometrics.requestBiometrics(any()) }
    }

    @Test
    fun publicInputConsentIsSingleUseAndRechecksOwnership() = runTest {
        val fixture = Fixture(publicAmount = 100L)
        val warning = PublicInputWarning()
        suspend fun attempt() = fixture.approve { total ->
            assertEquals(Zatoshi(100), total)
            warning.confirm(fixture.visit, total)
        }
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { attempt() }
        val first = checkNotNull(warning.state.value)
        first.onBack()
        cancelled.await()
        assertNull(warning.state.value)
        val changed = async(start = CoroutineStart.UNDISPATCHED) { attempt() }
        val current = checkNotNull(warning.state.value)
        first.primaryAction.onClick()
        assertTrue(!changed.isCompleted)
        fixture.sameOwner = false
        current.primaryAction.onClick()
        changed.await()
        coVerify(exactly = 0) { fixture.biometrics.requestBiometrics(any()) }
        fixture.sameOwner = true
        val accepted = async(start = CoroutineStart.UNDISPATCHED) { attempt() }
        checkNotNull(warning.state.value).primaryAction.onClick()
        accepted.await()
        coVerify(exactly = 1) { fixture.biometrics.requestBiometrics(any()) }
        assertIs<NavigationCommand.Replace>(fixture.deliver())
    }

    @Test
    fun publicInputApprovalCannotSurviveLeavingReview() = runTest {
        val fixture = Fixture(publicAmount = 1L)
        fixture.approve {
            fixture.visit.end()
            true
        }
        coVerify(exactly = 0) { fixture.biometrics.requestBiometrics(any()) }
    }

    @Test
    fun cancelledOrFailedAuthenticationCannotQueueAndReleasesTheReviewForRetry() = runTest {
        val fixture = Fixture()
        for (error in listOf(BiometricsFailureException(), BiometricsCancelledException())) {
            coEvery { fixture.biometrics.requestBiometrics(any()) } throws error
            fixture.approve()
            fixture.assertNoHandoff()
        }
        coEvery { fixture.biometrics.requestBiometrics(any()) } returns Unit
        fixture.approve()
        assertIs<NavigationCommand.Replace>(fixture.deliver())
        fixture.approve()
        assertNull(fixture.deliver())
        verify(exactly = 1) { fixture.payments.queue(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun viewOnlyReviewCannotAuthenticateOrHandOffEvenWithAPublishedProposal() = runTest {
        val fixture = Fixture(account = EditAccountFixtures.viewOnly())
        fixture.approve()
        coVerify(exactly = 0) { fixture.biometrics.requestBiometrics(any()) }
        fixture.assertNoHandoff()
    }

    @Test
    fun hardwareRoutesCarryTheApprovalInsteadOfSubmittingSoftware() = runTest {
        val qr = Fixture(account = EditAccountFixtures.keystone())
        every { qr.keystone.hardwarePayments.approve(any(), any(), null, any()) } returns mockk(relaxed = true) {
            every { id } returns "keystone-id"
        }
        qr.approve()
        val route = assertIs<NavigationCommand.Replace>(qr.deliver())
        assertEquals(listOf(BoundKeystoneSignArgs("keystone-id")), route.routes)
        verify { qr.keystone.hardwarePayments.approve(refEq(qr.proposal), refEq(qr.account), null, any()) }
        val usb = Fixture(account = EditAccountFixtures.ledger())
        every { usb.ledger.hardwarePayments.approve(any(), any(), null, any()) } returns mockk(relaxed = true) {
            every { id } returns "ledger-id"
        }
        every { usb.navigator.approvedSignRoute("ledger-id") } returns "approved-route"
        usb.approve()
        assertEquals(listOf("approved-route"), assertIs<NavigationCommand.Forward>(usb.deliver()).routes)
        verify { usb.ledger.hardwarePayments.approve(refEq(usb.proposal), refEq(usb.account), null, any()) }
        for (fixture in listOf(qr, usb)) {
            verify(exactly = 0) { fixture.payments.queue(any(), any(), any(), any(), any(), any()) }
        }
    }

    private class Fixture(
        publicAmount: Long = 0L,
        val account: WalletAccount = EditAccountFixtures.zodl(),
    ) {
        val keystone = mockk<KeystoneProposalRepository>(relaxed = true)
        val ledger = mockk<LedgerProposalPipeline>(relaxed = true)
        val navigator = mockk<LedgerNavigator>()
        val proposal = mockk<SendTransactionProposal> {
            every { this@mockk.proposal } returns mockk {
                every { amountDrawnFrom(TransactionPool.TRANSPARENT) } returns Zatoshi(publicAmount)
            }
        }
        var sameOwner = true
        val visit = ScreenVisit()
        val biometrics = mockk<BiometricRepository>(relaxed = true)
        val prefill = PrefillSendUseCase(
            mockk {
                every { allAccounts } returns kotlinx.coroutines.flow.MutableStateFlow(listOf(account))
                every { selectionRevision } returns 1L
            },
            AppAccessSession().apply { unlock() },
            WalletWriteAccess()
        )
        val payments = mockk<QueueReviewedPaymentUseCase> {
            every { queue(any(), any(), any(), any(), any(), any()) } returns
                BoundTransactionProgressArgs("original-payment")
        }
        val preparation = mockk<PreparePaymentReviewUseCase> {
            every { isPublished(account, proposal) } returns true
        }
        private val reviews = ReviewedPaymentStore(mockk(), AppAccessSession(), WalletWriteAccess())
        private val expected = reviews.bind(
            proposal,
            PaymentDraftOwner(account, "sender", { sameOwner }, { sameOwner }),
        )
        private val navigation = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        private val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        private val router = mockk<NavigationRouter> {
            every { custom(capture(navigation)) } answers { }
        }
        val software = mockk<ZashiProposalRepository>(relaxed = true)
        private val useCase = SubmitProposalUseCase(
            navigationRouter = router,
            accountDataSource = mockk(),
            zashiProposalRepository = software,
            keystoneProposalRepository = keystone,
            ledgerProposalPipeline = ledger,
            ledgerNavigator = navigator,
            biometricRepository = biometrics,
            swapRepository = mockk(),
            reviews = reviews,
            preparation = preparation,
            reviewedPayments = payments,
        )

        fun assertNoHandoff() {
            assertTrue(!navigation.isCaptured)
            verify(exactly = 0) { payments.queue(any(), any(), any(), any(), any(), any()) }
        }

        fun attachPrefill(job: Job) = expected.attachPrefill(job)

        suspend fun approve(confirm: suspend (Zatoshi) -> Boolean = { error("Unexpected public input") }) =
            useCase.submitReviewed(expected, "review", visit, confirm)

        fun deliver(): NavigationCommand? =
            (navigation.captured(entry) as? NavigationCommand.FromEntry)?.resolve?.invoke(entry)
    }
}
