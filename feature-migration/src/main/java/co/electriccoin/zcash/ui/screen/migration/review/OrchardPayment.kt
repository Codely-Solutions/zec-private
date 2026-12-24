package co.electriccoin.zcash.ui.screen.migration.review

import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.Zatoshi

/** The amount credited to Ironwood excludes the network fee. */
internal fun Proposal.orchardPayment(available: Zatoshi): Zatoshi {
    val paid = totalPaymentAmount()
    val fee = totalFeeRequired()
    val drawn = amountDrawnFrom(TransactionPool.ORCHARD)
    check(transactionCount() == 1 && changeAmount() == Zatoshi(0L))
    check(TransactionPool.entries.all { it == TransactionPool.ORCHARD || amountDrawnFrom(it) == Zatoshi(0L) })
    check(paid.value > 0 && drawn.value <= available.value && drawn.value - paid.value == fee.value)
    return paid
}
