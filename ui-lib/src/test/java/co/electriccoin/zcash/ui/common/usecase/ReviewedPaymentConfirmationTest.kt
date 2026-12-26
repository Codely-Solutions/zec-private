package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

        verify(exactly = 1) {
            fixture.payments.queue(refEq(fixture.proposal), refEq(fixture.account), null, any(), any())
        }
    }

    @Test
    fun changingTheAccountDuringAuthenticationPreventsSubmission() = runTest {
        val fixture = Fixture()
        coEvery { fixture.biometrics.requestBiometrics(any()) } coAnswers { fixture.sameOwner = false }

        fixture.approve()

        assertNull(fixture.deliver())
        verify(exactly = 0) { fixture.payments.queue(any(), any(), any(), any(), any()) }
    }

    @Test
    fun replacingTheProposalAfterAuthenticationPreventsSubmission() = runTest {
        val fixture = Fixture()
        fixture.approve()
        every { fixture.preparation.isPublished(fixture.account, fixture.proposal) } returns false

        assertNull(fixture.deliver())
        verify(exactly = 0) { fixture.payments.queue(any(), any(), any(), any(), any()) }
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
        suspend fun attempt() = fixture.approve { warning.confirm(fixture.visit) }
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

    private class Fixture(publicAmount: Long = 0L) {
        val account = EditAccountFixtures.zodl()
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
            every { queue(any(), any(), any(), any(), any()) } returns BoundTransactionProgressArgs("original-payment")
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
        private val useCase = SubmitProposalUseCase(
            navigationRouter = router,
            accountDataSource = mockk(),
            zashiProposalRepository = mockk(),
            keystoneProposalRepository = mockk(),
            ledgerProposalPipeline = mockk(),
            ledgerNavigator = mockk(),
            biometricRepository = biometrics,
            swapRepository = mockk(),
            metadataRepository = mockk(),
            processSwapTransaction = mockk(),
            prefillSend = prefill,
            navigateToError = mockk(),
            reviews = reviews,
            preparation = preparation,
            reviewedPayments = payments,
        )

        fun attachPrefill(job: Job) = expected.attachPrefill(job)

        suspend fun approve(confirm: suspend () -> Boolean = { error("Unexpected public input") }) =
            useCase.submitReviewed(expected, "review", visit, confirm)

        fun deliver(): NavigationCommand? =
            (navigation.captured(entry) as? NavigationCommand.FromEntry)?.resolve?.invoke(entry)
    }
}
