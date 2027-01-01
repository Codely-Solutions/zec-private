package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import java.security.MessageDigest

internal fun paymentRecipientHash(address: String): String =
    MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }

// A mismatched report must not replace a funding reservation or signal a completed payment.
// Keep polling so a corrected report can settle it. A refund remains independently actionable.
internal fun TransactionSwapMetadata.verifySettlement(report: SwapQuoteStatus): SwapQuoteStatus {
    val target = approvedOutput
    if ((mode == SwapMode.FLEX_INPUT && target == null) || report.status == SwapStatus.REFUNDED) return report
    if (target != null || mode == SwapMode.EXACT_OUTPUT) {
        require(report.mode == mode) { "Payment mode changed" }
        approvedRecipientHash?.let { approved ->
            require(paymentRecipientHash(report.destinationAddress.address) == approved) { "Payment recipient changed" }
        }
    }
    // Legacy outgoing records may have no mode until the first provider report.
    require(mode == SwapMode.FLEX_INPUT || report.mode != SwapMode.FLEX_INPUT) {
        "Outgoing payment changed to a deposit"
    }
    return when {
        report.status != SwapStatus.SUCCESS -> report
        report.mode == SwapMode.EXACT_OUTPUT -> confirmPayment(report)
        target != null -> report.withConfirmedOutput(target)
        else -> report
    }
}

private fun TransactionSwapMetadata.confirmPayment(report: SwapQuoteStatus): SwapQuoteStatus {
    val target = approvedOutput ?: report.quotedAmountOut
    require(target.signum() > 0 && target.compareTo(report.quotedAmountOut) == 0) { "Payment target changed" }
    return report.withConfirmedOutput(target)
}

private fun SwapQuoteStatus.withConfirmedOutput(target: java.math.BigDecimal): SwapQuoteStatus {
    require(target.signum() > 0) { "Invalid approved minimum" }
    val received = executedAmountOut
    if (received != null && received >= target) return this
    // Keep polling for the missing payment or a refund without announcing success.
    return UnconfirmedPayout(this, target)
}

internal fun SwapQuoteStatus.refundHash(): String? =
    if (status == SwapStatus.REFUNDED || status == SwapStatus.SUCCESS) {
        refundAddress?.address?.takeIf { it.isNotBlank() }?.let(::paymentRecipientHash)
    } else null

// A successful payout can return part of the deposit. Missing amounts preserve earlier refunds.
internal fun refundConflict(
    approved: String?,
    reported: String?,
    prior: Boolean,
    status: SwapStatus?,
    amount: java.math.BigDecimal?,
): Boolean {
    if (approved == null || (status == SwapStatus.SUCCESS && amount?.signum() == 0)) return false
    val refund = status == SwapStatus.REFUNDED || amount?.signum() == 1 || prior
    return refund && (reported?.let { it != approved } ?: prior)
}
