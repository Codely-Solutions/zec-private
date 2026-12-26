package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface PaymentDraft {
    data class Send(val value: ZecSend) : PaymentDraft

    class ShieldedMax(
        val address: String,
        val memo: String,
        val sizeBound: cash.z.ecc.android.sdk.model.TransactionSizeBound,
    ) : PaymentDraft

    data class Donation(val value: ZecSend) : PaymentDraft

    data class Zip321(val uri: String) : PaymentDraft
    data class Swap(val value: ZecSend, val quote: SwapQuote) : PaymentDraft
}

class PaymentDraftOwner(
    val account: WalletAccount,
    internal val entryId: String?,
    internal val permitsWallet: () -> Boolean = { false },
    internal val permits: () -> Boolean,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PaymentDraftOwner>

    fun requireCurrent() {
        if (!permits()) throw CancellationException("Payment preparation is no longer current")
    }
}

suspend fun ProposalDataSource.preparePayment(owner: PaymentDraftOwner, draft: PaymentDraft): SendTransactionProposal {
    owner.requireCurrent()
    val account = owner.account
    return when (draft) {
        is PaymentDraft.Send -> createProposal(account, draft.value)
        is PaymentDraft.ShieldedMax -> {
            require(account is ZodlAccount && draft.address != DonationPolicy.recipient())
            createShieldedMax(account, draft)
        }
        is PaymentDraft.Donation -> {
            require(account is ZodlAccount && draft.value.destination.address == DonationPolicy.recipient())
            createProposal(account, draft.value).copy(isDonation = true)
        }

        is PaymentDraft.Zip321 -> createOwnedZip321Proposal(owner, draft.uri)
        is PaymentDraft.Swap -> when (draft.quote.mode) {
            SwapMode.EXACT_INPUT -> createExactInputProposal(account, draft.value, draft.quote)
            SwapMode.EXACT_OUTPUT -> createExactOutputProposal(account, draft.value, draft.quote)
            SwapMode.FLEX_INPUT -> error("Incoming swaps use external funding.")
        }
    }
}

private suspend fun ProposalDataSource.createOwnedZip321Proposal(
    owner: PaymentDraftOwner,
    uri: String,
): Zip321TransactionProposal = try {
    createZip321Proposal(owner.account, uri)
} catch (error: TransactionProposalNotCreatedException) {
    currentCoroutineContext().ensureActive()
    Twig.error { "Unable to create ZIP321 proposal" }
    throw error
} catch (error: InsufficientFundsException) {
    currentCoroutineContext().ensureActive()
    Twig.error { "Insufficient funds for ZIP321 proposal" }
    throw error
}

fun MutableStateFlow<TransactionProposal?>.requireOwnedPaymentSlot(
    owner: PaymentDraftOwner,
    previous: TransactionProposal?,
) {
    owner.requireCurrent()
    if (value !== previous) throw CancellationException("Another payment replaced the prepared draft")
}

suspend fun MutableStateFlow<TransactionProposal?>.publishOwnedPayment(
    owner: PaymentDraftOwner,
    previous: TransactionProposal?,
    proposal: TransactionProposal,
    install: () -> Unit = {},
) {
    currentCoroutineContext().ensureActive()
    synchronized(this) {
        requireOwnedPaymentSlot(owner, previous)
        if (!compareAndSet(previous, proposal) || value !== proposal) {
            throw CancellationException("Another payment replaced the prepared draft")
        }
        install()
    }
}

suspend fun MutableStateFlow<TransactionProposal?>.prepareOwnedShield(
    owner: PaymentDraftOwner,
    proposals: ProposalDataSource,
    create: suspend (TransactionProposal, WalletAccount) -> Pczt,
    install: (TransactionProposal, WalletAccount, Pczt) -> Unit,
    clear: (TransactionProposal) -> Unit,
): ShieldTransactionProposal {
    val previous = value
    owner.requireCurrent()
    val shield = proposals.createShieldProposal(owner.account)
    requireOwnedPaymentSlot(owner, previous)
    val pczt = create(shield, owner.account)
    try {
        publishOwnedPayment(owner, previous, shield) { install(shield, owner.account, pczt) }
    } catch (failure: IllegalStateException) {
        clear(shield)
        throw failure
    }
    return shield
}
