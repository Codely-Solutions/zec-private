package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import java.util.UUID

/** The route keeps an opaque ID. Payment data stays in the original wallet session. */
class ReviewedPaymentStore(
    private val accounts: AccountDataSource,
    private val appAccess: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
) {
    private val current = MutableStateFlow<Review?>(null)

    internal fun bind(proposal: SendTransactionProposal, permitsWallet: () -> Boolean): ReviewTransactionArgs {
        val id = UUID.randomUUID().toString()
        current.value = Review(id, proposal, permitsWallet)
        return ReviewTransactionArgs(id)
    }

    internal fun observe(routeId: String?) =
        combine(current, accounts.allAccounts, appAccess.grantChanges(), walletWriteAccess.version) { review, _, _, _ ->
            review?.takeIf { routeId == it.id && it.permitsWallet() }?.proposal
        }

    internal fun captureApproval(routeId: String?, proposal: SendTransactionProposal): (() -> Boolean)? =
        current.value?.takeIf { routeId == it.id && proposal === it.proposal && it.permitsWallet() }?.permitsWallet

    internal fun discard(id: String?) {
        val review = current.value
        if (review?.id == id) current.compareAndSet(review, null)
    }

    private data class Review(
        val id: String,
        val proposal: SendTransactionProposal,
        val permitsWallet: () -> Boolean,
    )
}
