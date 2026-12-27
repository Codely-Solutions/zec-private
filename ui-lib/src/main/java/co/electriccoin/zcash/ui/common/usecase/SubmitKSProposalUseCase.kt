package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository

class SubmitKSProposalUseCase(
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val navigationRouter: NavigationRouter,
    private val reviewedPayments: QueueReviewedPaymentUseCase,
) {
    internal suspend fun submitApproved(
        approval: HardwarePaymentApproval,
        entryId: String,
        ownsScanner: () -> Boolean,
    ): Boolean {
        val hardware = keystoneProposalRepository.hardwarePayments
        var queued = false
        return try {
            navigationRouter.deliverFromVisit(entryId, { ownsScanner() && hardware.hasSignature(approval) }) {
                val permits = { hardware.find(approval.id) === approval }
                val route = reviewedPayments.queue(
                    approval.proposal, approval.account, approval.reviewedQuote, permits,
                    onFinished = { hardware.clear(finished = approval) },
                ) { admission ->
                    keystoneProposalRepository.submitHardwarePayment(approval, admission)
                }
                queued = route != null
                if (route == null) {
                    NavigationCommand.Back
                } else {
                    approval.retirePrefillAfterHandoff()
                    NavigationCommand.Replace(listOf(route))
                }
            }
            queued
        } finally {
            if (!queued) {
                hardware.releaseSignature(approval)
                if (!approval.quoteAllowsSigning()) keystoneProposalRepository.discardUnsigned(approval.id)
            }
        }
    }
}
