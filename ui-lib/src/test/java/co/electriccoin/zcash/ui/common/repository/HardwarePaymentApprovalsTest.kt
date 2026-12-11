package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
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
        val approvals = HardwarePaymentApprovals(backgroundScope, dataSource) { proposal }
        approvals.prepare(proposal, account, pczt(1))

        val first = approvals.approve(proposal, account, null) { true }
        assertTrue(approvals.acceptSignature(first, pczt(3)))
        val second = approvals.approve(proposal, account, null) { true }

        assertNotEquals(first.id, second.id)
        assertNull(approvals.find(first.id))
        assertFalse(approvals.hasSignature(second))
        assertFalse(approvals.acceptSignature(first, pczt(3)))
        coVerify(exactly = 0) { dataSource.submitApprovedTransaction(any(), any()) }
    }

    @Test
    fun signingAndProofsReachTheSdkOnlyForTheSameApproval() = runTest {
        val proof = pczt(2)
        val signature = pczt(3)
        val dataSource = mockk<ProposalDataSource>()
        val proposal = mockk<TransactionProposal>()
        val account = EditAccountFixtures.zodl()
        val approvals = HardwarePaymentApprovals(this, dataSource) { proposal }
        var allowed = true
        coEvery { dataSource.addProofsToPczt(any()) } returns proof
        coEvery { dataSource.submitApprovedTransaction(any(), any()) } coAnswers {
            secondArg<PaymentSubmissionAdmission>().beforeCreation()
            secondArg<PaymentSubmissionAdmission>().beforeFirstSubmission()
            mockk<SubmitResult>()
        }
        approvals.prepare(proposal, account, pczt(1))
        val approval = approvals.approve(proposal, account, null) { allowed }
        assertTrue(approvals.acceptSignature(approval, signature))

        approvals.submit(approval, PaymentSubmissionAdmission({}, {}))
        allowed = false

        coVerify(exactly = 1) {
            dataSource.submitApprovedTransaction(ApprovedSdkPayment.Hardware(proof, signature), any())
        }
        assertNull(approvals.find(approval.id))
    }

    private fun pczt(id: Int) = Pczt(byteArrayOf(id.toByte()))
}
