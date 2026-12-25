package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import kotlinx.coroutines.flow.StateFlow

/** Observe both halves of payment progress through the same signing backend. */
interface ProposalStateSource {
    val transactionProposal: StateFlow<TransactionProposal?>
    val submitState: StateFlow<SubmitProposalState?>
}
