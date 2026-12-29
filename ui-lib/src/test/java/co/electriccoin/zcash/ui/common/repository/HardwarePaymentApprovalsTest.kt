package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertSame
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HardwarePaymentApprovalsTest {
    @Test
    fun aNewApprovalForTheSamePreparationCannotUseTheOldSignature() = runTest {
        val dataSource = mockk<ProposalDataSource>()
        val proposal = mockk<TransactionProposal>()
        val account = EditAccountFixtures.zodl()
        coEvery { dataSource.addProofsToPczt(any()) } returns pczt(2)
        val slot = MutableStateFlow<TransactionProposal?>(proposal)
        val approvals = HardwarePaymentApprovals(backgroundScope, dataSource, slot = slot)
        approvals.prepare(proposal, account, pczt(1))

        val first = approvals.approve(proposal, account, null) { true }
        assertTrue(approvals.acceptSignature(first, pczt(3)))
        val second = approvals.approve(proposal, account, null) { true }

        approvals.clear(finished = first)
        assertSame(second, approvals.find(second.id))
        assertSame(proposal, slot.value)
        assertNotEquals(first.id, second.id)
        assertNull(approvals.find(first.id))
        assertFalse(approvals.hasSignature(second))
        assertFalse(approvals.acceptSignature(first, pczt(3)))
        coVerify(exactly = 0) { dataSource.submitApprovedTransaction(any(), any()) }
        approvals.clear(finished = second)
        assertNull(slot.value)
        assertNull(approvals.find(second.id))
    }

    @Test
    fun signingAndProofsReachTheSdkOnlyForTheSameApproval() = runTest {
        val deadline = kotlin.time.Instant.fromEpochSeconds(2_000_000_000)
        val proof = pczt(2)
        val signature = pczt(3)
        val dataSource = mockk<ProposalDataSource>()
        val proposal = mockk<TransactionProposal>()
        val account = EditAccountFixtures.zodl()
        val approvals = HardwarePaymentApprovals(this, dataSource, slot = MutableStateFlow(proposal))
        var allowed = true
        coEvery { dataSource.addProofsToPczt(any()) } returns proof
        coEvery { dataSource.submitApprovedTransaction(any(), any()) } coAnswers {
            kotlin.test.assertEquals(deadline, secondArg<PaymentSubmissionAdmission>().submitDeadline)
            secondArg<PaymentSubmissionAdmission>().beforeCreation()
            secondArg<PaymentSubmissionAdmission>().beforeFirstSubmission()
            mockk<SubmitResult>()
        }
        approvals.prepare(proposal, account, pczt(1))
        val approval = approvals.approve(proposal, account, null) { allowed }
        assertTrue(approvals.acceptSignature(approval, signature))

        approvals.submit(approval, PaymentSubmissionAdmission({}, {}, submitDeadline = deadline))
        allowed = false

        coVerify(exactly = 1) {
            dataSource.submitApprovedTransaction(ApprovedSdkPayment.Hardware(proof, signature), any())
        }
        assertNull(approvals.find(approval.id))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun relockingReleasesOnlyAnAbandonedUnsignedProposal() = runTest {
        val access = AppAccessSession()
        val slot = MutableStateFlow<TransactionProposal?>(null)
        val source = mockk<ProposalDataSource>()
        val account = EditAccountFixtures.keystone()
        coEvery { source.addProofsToPczt(any()) } returns pczt(2)
        val payments = HardwarePaymentApprovals(backgroundScope, source, access, slot = slot)
        fun prepare(): HardwarePaymentApproval {
            access.unlock()
            val proposal = ShieldTransactionProposal(proposal = mockk())
            slot.value = proposal
            payments.prepare(proposal, account, pczt(1))
            return payments.approve(proposal, account, null) { true }
        }

        val abandoned = prepare()
        runCurrent()
        access.lock()
        runCurrent()
        assertNull(slot.value)
        assertNull(payments.find(abandoned.id))

        val old = prepare()
        access.lock()
        val replacement = prepare()
        runCurrent()
        payments.cancelLedgerApproval(old.id)
        assertSame(replacement.proposal, slot.value)
        payments.cancelLedgerApproval(replacement.id)
        assertNull(slot.value)

        val signed = prepare()
        assertTrue(payments.acceptSignature(signed, pczt(3)))
        access.lock()
        runCurrent()
        assertSame(signed.proposal, slot.value)
        assertNull(payments.find(signed.id))
    }

    @Test
    fun ledgerCancellationPreservesThePaymentForRetryUntilSigningWins() = runTest {
        val proposal = mockk<TransactionProposal>()
        val slot = MutableStateFlow<TransactionProposal?>(proposal)
        val source = mockk<ProposalDataSource>()
        coEvery { source.addProofsToPczt(any()) } returns pczt(2)
        val payments = HardwarePaymentApprovals(backgroundScope, source, slot = slot)
        val account = EditAccountFixtures.ledger()
        payments.prepare(proposal, account, pczt(1))
        val first = payments.approve(proposal, account, null) { true }
        assertTrue(payments.cancelLedgerApproval(first.id, forRepair = true))
        assertSame(proposal, slot.value)
        assertFalse(payments.acceptSignature(first, pczt(3)))

        val retry = payments.approve(proposal, account, null) { true }
        assertFalse(payments.cancelLedgerApproval(first.id, forRepair = true))
        assertTrue(payments.acceptSignature(retry, pczt(4)))
        assertFalse(payments.cancelLedgerApproval(retry.id, forRepair = true))
        assertFalse(payments.cancelLedgerApproval(retry.id))
        assertTrue(payments.hasSignature(retry))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun lockAfterLedgerCancelRetiresTheReviewWithoutClearingLegacySigning() = runTest {
        val access = AppAccessSession()
        val slot = MutableStateFlow<TransactionProposal?>(null)
        val account = EditAccountFixtures.ledger()
        val source = mockk<ProposalDataSource>()
        coEvery { source.addProofsToPczt(any()) } returns pczt(2)
        val payments = HardwarePaymentApprovals(backgroundScope, source, access, slot = slot)
        val proposal = mockk<TransactionProposal>()
        access.unlock()
        slot.value = proposal
        payments.prepare(proposal, account, pczt(1), reviewOwned = true)
        val review = payments.approve(proposal, account, null) { true }
        assertTrue(payments.cancelLedgerApproval(review.id))
        assertSame(proposal, slot.value)
        access.lock()
        runCurrent()
        assertNull(slot.value)

        access.unlock()
        slot.value = proposal
        payments.prepare(proposal, account, pczt(2))
        access.lock()
        runCurrent()
        assertSame(proposal, slot.value)
    }

    private fun pczt(id: Int) = Pczt(byteArrayOf(id.toByte()))
}
