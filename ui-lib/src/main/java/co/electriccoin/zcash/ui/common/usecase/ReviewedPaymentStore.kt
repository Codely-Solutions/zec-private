package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import java.util.UUID

/** Binds the prepared payment to the account, engine and wallet that owned the initiating action. */
class ReviewedPaymentStore(
    private val accounts: AccountDataSource,
    private val appAccess: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
) {
    private val review = MutableStateFlow<ReviewedPayment?>(null)
    internal val current = review.asStateFlow()
    internal val active
        get() = combine(
            current,
            appAccess.grantChanges(),
            walletWriteAccess.admissionChanges,
            accounts.selectionChecks,
        ) { value, _, _, _ -> value?.takeIf(::permits) }

    internal suspend fun capture(
        displayed: WalletAccount,
        entryId: String?,
        ownsVisit: () -> Boolean,
    ): PaymentDraftOwner? {
        val grant = appAccess.capture()?.takeIf { ownsVisit() } ?: return null
        val wallet = walletWriteAccess.token()
        return accounts.confirmSelection(displayed)?.let { original ->
            val permitsWallet = { grant() && walletWriteAccess.permits(wallet) && original.canOperate() }
            val permitsDraft = { ownsVisit() && permitsWallet() }
            PaymentDraftOwner(displayed, entryId, permitsWallet, permitsDraft).takeIf { permitsDraft() }
        }
    }

    internal fun bind(
        proposal: SendTransactionProposal,
        owner: PaymentDraftOwner,
        quote: SwapQuoteData.Success? = null,
    ): ReviewedPayment {
        owner.requireCurrent()
        return ReviewedPayment(UUID.randomUUID().toString(), proposal, owner, quote).also { review.value = it }
    }

    internal fun findSwap(proposal: SendTransactionProposal, quote: SwapQuoteData.Success): ReviewedPayment? =
        review.value?.takeIf { it.proposal === proposal && it.quote === quote && permits(it) }

    internal fun permits(expected: ReviewedPayment): Boolean =
        review.value === expected && expected.owner.permitsWallet()

    internal fun discard(expected: ReviewedPayment) {
        review.compareAndSet(expected, null)
    }
}

internal class ReviewedPayment(
    val id: String,
    val proposal: SendTransactionProposal,
    val owner: PaymentDraftOwner,
    val quote: SwapQuoteData.Success? = null,
) {
    private var initialPrefill: Job? = null

    fun attachPrefill(request: Job) {
        initialPrefill = request
    }

    fun discardPrefill() {
        initialPrefill?.cancel()
        initialPrefill = null
    }
}
