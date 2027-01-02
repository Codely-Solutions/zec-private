package co.electriccoin.zcash.ui.common.model

import java.math.BigDecimal
import java.time.Instant

interface SwapQuoteStatus {
    val originAsset: SwapAsset
    val destinationAsset: SwapAsset
    val depositAddress: SwapAddress
    val destinationAddress: SwapAddress
    val refundAddress: SwapAddress? get() = null

    /** Quote creation can precede the deposit by hours. */
    val timestamp: Instant
    val statusUpdatedAt: Instant? get() = null
    val deadline: kotlin.time.Instant

    val status: SwapStatus

    val isSlippageRealized: Boolean
    val maxSlippage: BigDecimal
    val mode: SwapMode

    val amountInFormatted: BigDecimal
    val amountInUsd: BigDecimal?
    val amountOutFormatted: BigDecimal
    val amountOutUsd: BigDecimal?
    val minimumAmountIn: BigDecimal? get() = null
    val quotedAmountIn: BigDecimal get() = amountInFormatted
    val quotedAmountOut: BigDecimal get() = amountOutFormatted
    val executedAmountIn: BigDecimal? get() = null
    val executedAmountOut: BigDecimal? get() = null
    val originTransactionIds: List<String> get() = emptyList()
    val destinationTransactionIds: List<String> get() = emptyList()
    val depositedAmountFormatted: BigDecimal?
    val refundedFormatted: BigDecimal?
}

/** A provider success that did not confirm the approved payout. Continue polling. */
internal class UnconfirmedPayout(
    report: SwapQuoteStatus,
    val requiredAmount: BigDecimal,
) : SwapQuoteStatus by report {
    override val status = SwapStatus.PROCESSING
}

enum class ProcessingNotice(val diagnostics: Boolean) {
    RECENT(false), UNKNOWN(false), DIAGNOSTICS_ONLY(true), NO_UPDATE(true)
}

// A quote can predate funding. Only the provider's own update can establish inactivity.
internal fun SwapQuoteStatus.processingNotice(now: Instant = Instant.now()): ProcessingNotice? {
    if (status != SwapStatus.PROCESSING) return null
    val update = statusUpdatedAt
    return when {
        !processingHelpDue(update ?: timestamp, now) ->
            if (update == null) ProcessingNotice.UNKNOWN else ProcessingNotice.RECENT
        update == null -> ProcessingNotice.DIAGNOSTICS_ONLY
        else -> ProcessingNotice.NO_UPDATE
    }
}

internal fun processingHelpDue(since: Instant, now: Instant = Instant.now()): Boolean =
    java.time.Duration.between(since, now) >= java.time.Duration.ofHours(1)
