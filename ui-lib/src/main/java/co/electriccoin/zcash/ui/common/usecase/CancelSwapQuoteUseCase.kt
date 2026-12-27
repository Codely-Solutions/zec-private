package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository

class CancelSwapQuoteUseCase(
    private val swapRepository: SwapRepository,
    private val zashiProposalRepository: ZashiProposalRepository,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val navigationRouter: NavigationRouter,
) {
    internal fun cancelExpiredFrom(
        entryId: String,
        isCurrent: () -> Boolean,
        quote: SwapQuoteData.Success,
        proposal: SwapTransactionProposal? = null,
    ) = cancelDisplayedFrom(entryId, { isCurrent() && !quote.canFund() }, quote, proposal)

    internal fun cancelDisplayedFrom(
        entryId: String,
        isCurrent: () -> Boolean,
        quote: SwapQuoteData.Success,
        proposal: SwapTransactionProposal?,
    ) = navigationRouter.navigateFromVisit(entryId, isCurrent) {
        if (!swapRepository.clearQuoteIfCurrent(quote)) {
            null
        } else {
            if (proposal?.quote === quote.quote) {
                zashiProposalRepository.clear(proposal)
                keystoneProposalRepository.clear(proposal)
                ledgerProposalPipeline.clear(proposal)
            }
            NavigationCommand.Back
        }
    }

    internal fun cancelIncoming(expected: SwapQuoteData.Success) {
        if (swapRepository.clearQuoteIfCurrent(expected)) navigationRouter.back()
    }

    operator fun invoke() {
        zashiProposalRepository.clear()
        keystoneProposalRepository.clear()
        ledgerProposalPipeline.clear()
        swapRepository.clearQuote()
        navigationRouter.back()
    }
}
