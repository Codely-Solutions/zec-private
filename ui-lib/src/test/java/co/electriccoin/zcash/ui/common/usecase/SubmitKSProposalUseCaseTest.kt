package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import io.mockk.verifyOrder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class SubmitKSProposalUseCaseTest {
    @Test
    fun reviewedTransferRetiresOnlyTheApprovedPrefill() = runTest {
        val fx = Fixtures()
        val approval = mockk<HardwarePaymentApproval>(relaxed = true)
        val hardware = fx.keystoneProposalRepository.hardwarePayments
        every { hardware.hasSignature(approval) } returns true
        val entry = mockk<NavBackStackEntry> { every { id } returns "scanner" }
        val progress = co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs("payment")
        val proposal = approval.proposal
        val account = approval.account
        val quote = approval.reviewedQuote
        every { fx.payments.queue(proposal, account, quote, any(), any(), any()) } returns progress
        every { fx.navigationRouter.custom(any()) } answers {
            val navigate = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            val route = assertIs<NavigationCommand.FromEntry>(navigate(entry)).resolve(entry)
            assertEquals(NavigationCommand.Replace(listOf(progress)), route)
        }
        assertEquals(true, fx.useCase.submitApproved(approval, "scanner") { true })
        verify(exactly = 1) { approval.retirePrefillAfterHandoff() }
        verify(exactly = 0) { hardware.releaseSignature(any()) }
    }

    @Test
    fun expiredScanReleasesTheSignatureBeforeDiscardingItsUnsignedProposal() = runTest {
        val fx = Fixtures()
        val hardware = fx.keystoneProposalRepository.hardwarePayments
        val approval = mockk<HardwarePaymentApproval>(relaxed = true)
        every { approval.quoteAllowsSigning() } returns false
        every { approval.id } returns "expired"
        every { hardware.hasSignature(approval) } returns true
        val entry = mockk<NavBackStackEntry> { every { id } returns "scanner" }
        every { fx.navigationRouter.custom(any()) } answers {
            val navigate = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            assertEquals(NavigationCommand.Back, assertIs<NavigationCommand.FromEntry>(navigate(entry)).resolve(entry))
        }
        assertFalse(fx.useCase.submitApproved(approval, "scanner") { true })
        verifyOrder {
            hardware.releaseSignature(approval)
            fx.keystoneProposalRepository.discardUnsigned("expired")
        }
        coVerify(exactly = 0) { fx.keystoneProposalRepository.submitHardwarePayment(any(), any()) }
    }

    private class Fixtures {
        val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
        val navigationRouter = mockk<NavigationRouter>()
        val payments = mockk<QueueReviewedPaymentUseCase> {
            every { queue(any(), any(), any(), any(), any(), any()) } returns null
        }
        val useCase = SubmitKSProposalUseCase(keystoneProposalRepository, navigationRouter, payments)
    }
}
