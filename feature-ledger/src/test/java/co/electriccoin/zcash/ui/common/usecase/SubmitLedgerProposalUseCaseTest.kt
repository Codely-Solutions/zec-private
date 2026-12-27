package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.ui.common.repository.LedgerProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubmitLedgerProposalUseCaseTest {
    private val entry = mockk<NavBackStackEntry> { every { id } returns "sheet" }
    private val ledger = mockk<LedgerProposalRepository>(relaxed = true)
    private val approval = mockk<HardwarePaymentApproval>(relaxed = true) {
        every { id } returns "owner"
        every { reviewedQuote } returns null
    }
    private val queue = mockk<QueueReviewedPaymentUseCase>()
    private val router = mockk<NavigationRouter>()
    private val progress = BoundTransactionProgressArgs("payment")
    private val submit = SubmitLedgerProposalUseCase(ledger, router, queue)
    private val permits = slot<() -> Boolean>()
    private val finish = slot<() -> Unit>()
    private val broadcast = slot<suspend (PaymentSubmissionAdmission) -> SubmitResult>()
    private var delivered: NavigationCommand? = null

    private fun prepare(signed: Boolean = true, accepted: Boolean = true) {
        every { ledger.hardwarePayments.hasSignature(approval) } returns signed
        every { ledger.hardwarePayments.find("owner") } returns approval
        every { router.custom(any()) } answers {
            val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            val request = command(entry)
            delivered = if (signed) {
                assertIs<NavigationCommand.FromEntry>(request).resolve(entry)
            } else {
                assertNull(request)
                null
            }
        }
        val proposal = approval.proposal
        val account = approval.account
        val quote = approval.reviewedQuote
        every {
            queue.queue(
                proposal, account, quote,
                capture(permits), capture(finish), capture(broadcast)
            )
        } returns progress.takeIf { accepted }
    }

    @Test
    fun signedSwapQueuesItsReviewedQuoteAndRetiresOnlyItsPrefill() = runTest {
        val quote = mockk<SwapQuoteData.Success>()
        every { approval.proposal } returns mockk<SwapTransactionProposal>()
        every { approval.reviewedQuote } returns quote
        prepare()
        submit.submitApproved(approval, "sheet")
        assertEquals(NavigationCommand.ReplaceAll(listOf(progress)), delivered)
        verify(exactly = 1) { approval.retirePrefillAfterHandoff() }
        assertTrue(permits.captured())
        val admission = mockk<PaymentSubmissionAdmission>()
        coEvery { ledger.submitHardwarePayment(approval, admission) } returns mockk()
        broadcast.captured(admission)
        coVerify(exactly = 1) { ledger.submitHardwarePayment(approval, admission) }
        finish.captured()
        verify(exactly = 1) { ledger.finishApprovedSubmission(approval) }
        verify(exactly = 0) { ledger.refusedApprovedSubmission(any()) }
    }

    @Test
    fun replacingApprovalRevokesQueuedPermission() = runTest {
        prepare()
        submit.submitApproved(approval, "sheet")
        assertTrue(permits.captured())
        every { ledger.hardwarePayments.find("owner") } returns null
        assertFalse(permits.captured())
    }

    @Test
    fun missingSignatureCannotQueueOrClearPrefill() = runTest {
        prepare(signed = false)
        submit.submitApproved(approval, "sheet")
        assertNull(delivered)
        assertFalse(broadcast.isCaptured)
        verify(exactly = 0) { approval.retirePrefillAfterHandoff() }
        verify(exactly = 1) { ledger.refusedApprovedSubmission(approval) }
    }

    @Test
    fun refusedQueueReturnsToReviewWithoutClearingPrefill() = runTest {
        prepare(accepted = false)
        submit.submitApproved(approval, "sheet")
        assertEquals(NavigationCommand.Back, delivered)
        verify(exactly = 0) { approval.retirePrefillAfterHandoff() }
        verify(exactly = 1) { ledger.refusedApprovedSubmission(approval) }
    }
}
