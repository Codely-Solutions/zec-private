package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Commits an approved payment to its own progress route before opening an asynchronous submission. */
class QueueReviewedPaymentUseCase(
    private val submissions: SubmissionProgressStore,
    private val swaps: SwapRepository,
    private val funding: ProcessSwapTransactionUseCase,
) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @Suppress("LongParameterList")
    fun queue(
        proposal: TransactionProposal,
        account: WalletAccount,
        quote: SwapQuoteData.Success?,
        permits: () -> Boolean,
        submit: suspend (PaymentSubmissionAdmission) -> SubmitResult,
    ): BoundTransactionProgressArgs? = queue(proposal, account, quote, permits, {}, submit)

    @Suppress("LongParameterList")
    fun queue(
        proposal: TransactionProposal,
        account: WalletAccount,
        quote: SwapQuoteData.Success?,
        permits: () -> Boolean,
        onFinished: () -> Unit,
        submit: suspend (PaymentSubmissionAdmission) -> SubmitResult,
    ): BoundTransactionProgressArgs? {
        val eligible = { permits() && (quote == null || quote.canFund()) }
        if (!eligible() || !acceptQuote(proposal, quote)) return null
        return submissions.begin(proposal, account.sdkAccount.accountUuid)?.let { submission ->
            scope.launch {
                try {
                    run(submission, account, eligible, submit)
                } finally {
                    onFinished()
                }
            }
            BoundTransactionProgressArgs(submission.id)
        }
    }

    private fun acceptQuote(proposal: TransactionProposal, quote: SwapQuoteData.Success?): Boolean =
        if (proposal is SwapTransactionProposal) {
            quote != null && proposal.quote === quote.quote && swaps.clearIfCurrent(quote)
        } else {
            quote == null
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun run(
        progress: SubmissionProgress,
        account: WalletAccount,
        permits: () -> Boolean,
        submit: suspend (PaymentSubmissionAdmission) -> SubmitResult,
    ) {
        try {
            val result = when (val proposed = progress.proposal) {
                is SwapTransactionProposal -> funding.submitReviewedFunding(proposed, account, permits, submit)
                else -> {
                    val admit = { check(permits()) { "The reviewed payment is no longer current." } }
                    submit(PaymentSubmissionAdmission(admit, admit))
                }
            }
            progress.record(result)
        } catch (error: CancellationException) {
            progress.recordFailure(error)
            throw error
        } catch (error: Exception) {
            progress.recordFailure(error)
        }
    }
}
