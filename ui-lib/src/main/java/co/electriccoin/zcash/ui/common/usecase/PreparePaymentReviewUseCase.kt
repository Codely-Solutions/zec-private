package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.OwnedPaymentDraftRepository
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionArgs
import kotlinx.coroutines.Job

internal class PaymentReviewOrigin(
    val entryId: String,
    val account: WalletAccount,
    val isCurrent: () -> Boolean,
)

/** Prepares the exact draft the user selected and routes it back to the entry that requested it. */
class PreparePaymentReviewUseCase(
    private val router: NavigationRouter,
    private val software: ZashiProposalRepository,
    private val keystone: KeystoneProposalRepository,
    private val ledger: LedgerProposalPipeline,
    private val reviews: ReviewedPaymentStore,
) {
    internal suspend fun open(
        origin: PaymentReviewOrigin,
        draft: PaymentDraft,
        route: (ReviewTransactionArgs, SendTransactionProposal) -> NavigationCommand,
    ): Boolean {
        val owner = reviews.capture(origin.account, origin.entryId, origin.isCurrent) ?: return false
        val repository = repository(origin.account)
        val prepared = repository.preparePayment(draft, owner)
        val permits = { owner.permits() && isPublished(origin.account, prepared) }
        var handedOff = false
        return try {
            router.deliverFromVisit(origin.entryId, permits) {
                val review = reviews.bind(prepared, owner)
                route(ReviewTransactionArgs(review.id), prepared).also { handedOff = true }
            }
        } finally {
            if (!handedOff) repository.clear(prepared)
        }
    }

    internal fun attachPrefill(args: ReviewTransactionArgs, request: Job) {
        val prepared = reviews.current.value?.takeIf { it.id == args.reviewId }
        if (prepared == null) request.cancel() else prepared.attachPrefill(request)
    }

    internal suspend fun captureSwap(account: WalletAccount, permits: () -> Boolean) =
        reviews.capture(account, entryId = null, ownsVisit = permits)

    internal suspend fun prepareSwap(
        owner: PaymentDraftOwner,
        draft: PaymentDraft.Swap,
        quote: SwapQuoteData.Success,
    ): Boolean {
        val repository = repository(owner.account)
        val prepared = repository.preparePayment(draft, owner)
        return if (owner.permits() && isPublished(owner.account, prepared)) {
            reviews.bind(prepared, owner, quote)
            true
        } else {
            repository.clear(prepared)
            false
        }
    }

    internal fun isPublished(account: WalletAccount, proposal: SendTransactionProposal): Boolean =
        proposal === when (account) {
            is ZodlAccount -> software.transactionProposal.value
            is KeystoneAccount -> keystone.transactionProposal.value
            is LedgerAccount -> ledger.transactionProposal.value
            is ViewOnlyAccount -> null
        }

    internal fun discard(expected: ReviewedPayment) {
        repository(expected.owner.account).clear(expected.proposal)
        reviews.discard(expected)
    }

    private fun repository(account: WalletAccount): OwnedPaymentDraftRepository = when (account) {
        is ZodlAccount -> software
        is KeystoneAccount -> keystone
        is LedgerAccount -> ledger
        is ViewOnlyAccount -> throw AccountOperationUnsupportedException.viewOnly()
    }
}
