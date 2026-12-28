package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.preparePayment
import co.electriccoin.zcash.ui.common.datasource.publishOwnedPayment
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.ZecSwapComposition
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex

interface MigrationSweepRepository : OwnedPaymentDraftRepository, ProposalStateSource {
    /** Publish the reviewed immediate migration through the ordinary signing and payment progress flow. */
    fun setMigrationSweepProposal(proposal: Proposal, amount: Zatoshi)
}

interface ZashiProposalRepository : MigrationSweepRepository, SoftwarePaymentSubmission {
    val isShielding: Boolean

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createProposal(zecSend: ZecSend): RegularTransactionProposal

    suspend fun createDonationProposal(zecSend: ZecSend): RegularTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createZip321Proposal(zip321Uri: String): Zip321TransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactInputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactInputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactOutputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactOutputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun submitShield(
        account: ZodlAccount,
        review: suspend (ShieldTransactionProposal) -> Boolean,
        permitted: () -> Boolean,
    ): SubmitResult?

    suspend fun getTransactionProposal(): TransactionProposal

    fun clear()
}

interface OwnedPaymentDraftRepository {
    suspend fun preparePayment(draft: PaymentDraft, owner: PaymentDraftOwner): SendTransactionProposal

    fun clear(expected: TransactionProposal)
}

interface SoftwarePaymentSubmission {
    suspend fun submitApproved(
        expected: TransactionProposal,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult
}

@Suppress("TooManyFunctions")
class ZashiProposalRepositoryImpl(
    private val accountDataSource: AccountDataSource,
    private val proposalDataSource: ProposalDataSource,
    private val zashiSpendingKeyDataSource: ZashiSpendingKeyDataSource,
) : ZashiProposalRepository {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override val transactionProposal = MutableStateFlow<TransactionProposal?>(null)

    private val shielding = Mutex()
    override val isShielding: Boolean get() = shielding.isLocked

    override val submitState = MutableStateFlow<SubmitProposalState?>(null)

    override suspend fun createProposal(zecSend: ZecSend): RegularTransactionProposal =
        createProposalInternal {
            proposalDataSource.createProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend
            )
        }

    override suspend fun createDonationProposal(zecSend: ZecSend): RegularTransactionProposal =
        createProposalInternal {
            val account = accountDataSource.getSelectedAccount()
            require(account is co.electriccoin.zcash.ui.common.model.ZodlAccount)
            require(zecSend.destination.address == DonationPolicy.recipient())
            proposalDataSource.createProposal(account, zecSend).copy(isDonation = true)
        }

    override suspend fun createZip321Proposal(zip321Uri: String): Zip321TransactionProposal =
        createProposalInternal {
            proposalDataSource.createZip321Proposal(
                account = accountDataSource.getSelectedAccount(),
                zip321Uri = zip321Uri
            )
        }

    override suspend fun createExactInputSwapProposal(
        zecSend: ZecSend,
        quote: SwapQuote,
    ): ExactInputSwapTransactionProposal =
        createProposalInternal {
            proposalDataSource.createExactInputProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend,
                quote = quote
            )
        }

    override suspend fun createExactOutputSwapProposal(
        zecSend: ZecSend,
        quote: SwapQuote,
    ): ExactOutputSwapTransactionProposal =
        createProposalInternal {
            proposalDataSource.createExactOutputProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend,
                quote = quote
            )
        }

    // Shielding has no Send review screen. Never publish, consume or clear another flow's draft.
    override suspend fun submitShield(
        account: ZodlAccount,
        review: suspend (ShieldTransactionProposal) -> Boolean,
        permitted: () -> Boolean,
    ): SubmitResult? {
        // Automatic endpoint changes rebuild the synchronizer. Keep Send state independent.
        check(shielding.tryLock()) { "Shielding already in progress" }
        try {
            val validate = { check(permitted()) { "Shielding session changed" } }
            validate()
            val shield = proposalDataSource.createShieldProposal(account)
            validate()
            if (!review(shield)) return null
            validate()
            val key = zashiSpendingKeyDataSource.paymentSigner()
            validate()
            return proposalDataSource.submitApprovedTransaction(
                ApprovedSdkPayment.Software(shield.proposal, key),
                PaymentSubmissionAdmission(beforeCreation = validate, beforeFirstSubmission = validate)
            )
        } finally {
            shielding.unlock()
        }
    }

    override fun setMigrationSweepProposal(proposal: Proposal, amount: Zatoshi) {
        replaceProposal(MigrationSweepTransactionProposal(amount, proposal))
    }

    override suspend fun preparePayment(draft: PaymentDraft, owner: PaymentDraftOwner): SendTransactionProposal {
        val previous = transactionProposal.value
        val prepared = proposalDataSource.preparePayment(owner, draft)
        transactionProposal.publishOwnedPayment(owner, previous, prepared) { submitState.value = null }
        return prepared
    }

    override suspend fun submitApproved(
        expected: TransactionProposal,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult {
        val validateOwner = {
            check(transactionProposal.value === expected) { "The reviewed payment is no longer current" }
        }
        return submitInternal(
            expected,
            PaymentSubmissionAdmission(
                beforeCreation = {
                    validateOwner()
                    admission.beforeCreation()
                },
                beforeFirstSubmission = {
                    validateOwner()
                    admission.beforeFirstSubmission()
                },
                onBroadcastAttempt = admission.onBroadcastAttempt,
            )
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun submitInternal(
        expected: TransactionProposal,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult = scope.async {
        synchronized(transactionProposal) {
            check(transactionProposal.value === expected) { "The reviewed payment is no longer current" }
            submitState.value = SubmitProposalState.Submitting
        }
        try {
            val signer = zashiSpendingKeyDataSource.paymentSigner()
            check(transactionProposal.value === expected) { "The reviewed payment is no longer current" }
            if (expected is RegularTransactionProposal && expected.isDonation) {
                require(expected.destination.address == DonationPolicy.recipient())
                DonationPolicy.requireShielded(
                    expected.proposal,
                    ZecSend(expected.destination, expected.amount, expected.memo, null)
                )
            }
            if (expected is SwapTransactionProposal) ZecSwapComposition.validate(expected.quote)
            val payment = ApprovedSdkPayment.Software(expected.proposal, signer)
            proposalDataSource.submitApprovedTransaction(payment, admission).also {
                publishResult(expected, it)
            }
        } catch (e: Exception) {
            publishResult(expected, SubmitResult.Error(e))
            throw e
        }
    }.await()

    private fun publishResult(expected: TransactionProposal, result: SubmitResult) = synchronized(transactionProposal) {
        if (transactionProposal.value === expected) submitState.value = SubmitProposalState.Result(result)
    }

    override suspend fun getTransactionProposal(): TransactionProposal = transactionProposal.filterNotNull().first()

    override fun clear() = replaceProposal(null)

    private fun replaceProposal(next: TransactionProposal?) = synchronized(transactionProposal) {
        transactionProposal.value = next
        submitState.value = null
    }

    override fun clear(expected: TransactionProposal) = synchronized(transactionProposal) {
        if (transactionProposal.value === expected) clear()
    }

    private inline fun <T : TransactionProposal> createProposalInternal(block: () -> T): T {
        val proposal =
            try {
                block()
            } catch (e: TransactionProposalNotCreatedException) {
                Twig.error { "Unable to create proposal" }
                clear()
                throw e
            } catch (e: InsufficientFundsException) {
                Twig.error { "Insufficient funds" }
                clear()
                throw e
            }
        replaceProposal(proposal)
        return proposal
    }
}
