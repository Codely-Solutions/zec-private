package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import java.security.MessageDigest

internal fun paymentRecipientHash(address: String): String =
    MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }

// A mismatched report must not replace a funding reservation or signal a completed payment.
// Keep polling so a corrected report can settle it. A refund remains independently actionable.
internal fun TransactionSwapMetadata.verifySettlement(report: SwapQuoteStatus): SwapQuoteStatus {
    if (mode == SwapMode.FLEX_INPUT || report.status == SwapStatus.REFUNDED) return report
    require(report.mode != SwapMode.FLEX_INPUT) { "Outgoing payment changed to a deposit" }
    if (mode == SwapMode.EXACT_OUTPUT) {
        require(report.mode == SwapMode.EXACT_OUTPUT) { "Payment mode changed" }
        approvedRecipientHash?.let { approved ->
            require(paymentRecipientHash(report.destinationAddress.address) == approved) { "Payment recipient changed" }
        }
    }
    // V2 records have no mode and are read as exact input until the first provider report.
    return if (report.status == SwapStatus.SUCCESS && report.mode == SwapMode.EXACT_OUTPUT) {
        confirmPayment(report)
    } else {
        report
    }
}

private fun TransactionSwapMetadata.confirmPayment(report: SwapQuoteStatus): SwapQuoteStatus {
    val target = approvedOutput ?: report.quotedAmountOut
    require(target.signum() > 0 && target.compareTo(report.quotedAmountOut) == 0) { "Payment target changed" }
    return report.withConfirmedOutput(target)
}

private fun SwapQuoteStatus.withConfirmedOutput(target: java.math.BigDecimal): SwapQuoteStatus {
    val received = executedAmountOut
    if (received != null && received >= target) return this
    require(received != null || refundedFormatted?.signum() == 1) { "Payment amount unconfirmed" }
    // Keep polling for the missing payment or a refund without announcing success.
    return object : SwapQuoteStatus by this {
        override val status = SwapStatus.PROCESSING
    }
}
