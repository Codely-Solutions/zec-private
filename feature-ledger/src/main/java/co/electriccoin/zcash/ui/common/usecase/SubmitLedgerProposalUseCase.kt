package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.ui.common.repository.LedgerProposalRepository

class SubmitLedgerProposalUseCase(
    private val ledgerProposalRepository: LedgerProposalRepository,
    private val navigationRouter: NavigationRouter,
    private val reviewedPayments: QueueReviewedPaymentUseCase,
) {
    suspend fun submitApproved(approval: HardwarePaymentApproval, entryId: String) {
        val hardware = ledgerProposalRepository.hardwarePayments
        var queued = false
        try {
            navigationRouter.deliverFromVisit(entryId, { hardware.hasSignature(approval) }) {
                val permits = { hardware.find(approval.id) === approval }
                val route = reviewedPayments.queue(
                    approval.proposal, approval.account, approval.reviewedQuote, permits,
                    onFinished = { ledgerProposalRepository.finishApprovedSubmission(approval) },
                ) { admission ->
                    ledgerProposalRepository.submitHardwarePayment(approval, admission)
                }
                queued = route != null
                if (queued) approval.retirePrefillAfterHandoff()
                if (route == null) NavigationCommand.Back else NavigationCommand.ReplaceAll(listOf(route))
            }
        } finally {
            if (!queued) ledgerProposalRepository.refusedApprovedSubmission(approval)
        }
    }
}
