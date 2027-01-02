package co.electriccoin.zcash.ui.common.mapper

import co.electriccoin.zcash.ui.design.util.TickerLocation.AFTER
import java.math.BigDecimal
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.design.util.stringResByDateTime
import java.time.ZoneId
import androidx.compose.ui.text.font.FontWeight
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiMessageState
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import co.electriccoin.zcash.ui.design.util.styledStringResource
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.common.model.ProcessingNotice
import co.electriccoin.zcash.ui.common.model.processingNotice
import co.electriccoin.zcash.ui.common.model.processingHelpDue
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata

internal fun SwapQuoteStatusData.payoutFeedback() = when {
    checkingPayout -> stringRes(R.string.private_swap_refreshing)
    error != null -> null
    else -> payoutCheckedAt?.let {
        stringRes(R.string.private_payout_checked, stringResByDateTime(it.atZone(ZoneId.systemDefault()), true))
    }
}

fun refundConflictMessage() = ZashiMessageState(
    title = stringRes(R.string.private_refund_conflict),
    text = styledStringResource(R.string.private_refund_conflict_details),
    type = ZashiMessageState.Type.ERROR,
)

class SwapSupportMapper {
    fun getMessage(
        quoteStatus: SwapQuoteStatus?,
        refreshFailed: Boolean = false,
        savedStatus: SwapStatus? = null,
        savedWarning: Boolean = false,
        originalMinimum: BigDecimal? = null,
    ): ZashiMessageState? =
        when (quoteStatus?.status) {
            SwapStatus.REFUNDED -> {
                ZashiMessageState(
                    title = stringRes(R.string.swapAndPay_refundTitle),
                    text = styledStringResource(R.string.swapAndPay_refundInfo),
                    type = ZashiMessageState.Type.WARNING,
                )
            }

            SwapStatus.FAILED -> {
                ZashiMessageState(
                    title = stringRes(R.string.swapAndPay_failedTitle),
                    text = styledStringResource(R.string.swapAndPay_failedMsg),
                    type = ZashiMessageState.Type.ERROR,
                )
            }

            SwapStatus.EXPIRED -> {
                ZashiMessageState(
                    title = stringRes(R.string.swapAndPay_expiredTitle),
                    text = styledStringResource(R.string.swapAndPay_expiredMsg),
                    type = ZashiMessageState.Type.ERROR,
                )
            }

            SwapStatus.INCOMPLETE_DEPOSIT -> depositMessage(quoteStatus, refreshFailed, originalMinimum)
            SwapStatus.PROCESSING -> processingMessage(quoteStatus, refreshFailed)
            SwapStatus.PENDING,
            SwapStatus.SUCCESS -> null
            null -> when {
                savedWarning -> unconfirmedPayout()
                refreshFailed && savedStatus == SwapStatus.INCOMPLETE_DEPOSIT -> unverifiedDeposit()
                else -> null
            }
        }

    private fun processingMessage(report: SwapQuoteStatus, refreshFailed: Boolean) = when {
        report is UnconfirmedPayout -> if (refreshFailed) unconfirmedPayout() else payoutWarning(report)
        refreshFailed || report.processingNotice() != ProcessingNotice.NO_UPDATE -> null
        else -> ZashiMessageState(
            title = stringRes(R.string.swapToZec_swapProcessing),
            text = styledStringResource(R.string.swapAndPay_processingMsg),
            type = ZashiMessageState.Type.INFO,
        )
    }

    fun getButton(quoteStatus: SwapQuoteStatus?, onSupportClicked: () -> Unit): ButtonState? =
        quoteStatus?.let {
            // Missing update times must not remove access to diagnostics for older swaps.
            val eligible = canRefreshReport(it) || it.processingNotice()?.diagnostics == true
            if (eligible) supportButton(onSupportClicked) else null
        }

    fun savedButton(
        saved: TransactionSwapMetadata,
        live: SwapQuoteStatus?,
        onSupportClicked: () -> Unit,
    ): ButtonState? {
        val eligible = if (live != null) {
            canRefreshReport(live)
        } else {
            // A local timestamp can unlock help, but cannot prove provider inactivity.
            val delayed = saved.status == SwapStatus.PROCESSING &&
                processingHelpDue(saved.lastDatedReport ?: saved.lastUpdated)
            saved.payoutUnconfirmed || canRefresh(saved.status) || delayed
        }
        return if (eligible) supportButton(onSupportClicked) else null
    }

    internal fun canRefreshReport(report: SwapQuoteStatus?, savedWarning: Boolean = false) =
        report is UnconfirmedPayout || canRefresh(report?.status) || (report == null && savedWarning)

    private fun canRefresh(status: SwapStatus?) =
        when (status) {
            SwapStatus.INCOMPLETE_DEPOSIT, SwapStatus.REFUNDED, SwapStatus.FAILED, SwapStatus.EXPIRED -> true
            SwapStatus.PROCESSING, SwapStatus.PENDING, SwapStatus.SUCCESS, null -> false
        }

    internal fun supportButton(onClick: () -> Unit) =
        ButtonState(
            text = stringRes(R.string.reportSwap_title),
            style = ButtonStyle.TERTIARY,
            onClick = onClick
        )

    private fun unverifiedDeposit() =
        ZashiMessageState(
            title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
            text = styledStringResource(R.string.private_deposit_unverified),
            type = ZashiMessageState.Type.WARNING,
        )

    private fun depositMessage(
        report: SwapQuoteStatus,
        refreshFailed: Boolean,
        originalMinimum: BigDecimal?,
    ) = when {
        refreshFailed -> unverifiedDeposit()
        originalMinimum != null && report.minimumAmountIn?.compareTo(originalMinimum) != 0 ->
            ZashiMessageState(
                title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
                text = styledStringResource(R.string.private_deposit_minimum_conflict),
                type = ZashiMessageState.Type.WARNING,
            )
        else -> createIncompleteDepositMessage(report)
    }

    private fun createIncompleteDepositMessage(quoteStatus: SwapQuoteStatus): ZashiMessageState {
        val deposited = quoteStatus.depositedAmountFormatted?.takeIf {
            it.signum() > 0 && it.stripTrailingZeros().scale() <= quoteStatus.originAsset.decimals
        }
        val minimum = quoteStatus.minimumAmountIn?.takeIf { it <= quoteStatus.quotedAmountIn }
        if (deposited == null || minimum == null || deposited >= minimum) {
            return ZashiMessageState(
                title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
                text = styledStringResource(R.string.incomplete_deposit_check_status),
                type = ZashiMessageState.Type.WARNING,
            )
        }
        val style =
            StyledStringStyle(
                color = StringResourceColor.WARNING,
                fontWeight = FontWeight.Bold
            )
        fun tokenAmount(value: BigDecimal) = stringResByCurrencyNumber(
            value, quoteStatus.originAsset.tokenTicker, minDecimals = 0, maxDecimals = quoteStatus.originAsset.decimals
        ).withStyle(style)
        return ZashiMessageState(
            stringRes(R.string.swapAndPay_status_incompleteDeposit),
            styledStringResource(
                R.string.transaction_detail_info_incomplete_deposit_message,
                StyledStringStyle(StringResourceColor.WARNING),
                tokenAmount(deposited),
                tokenAmount(minimum - deposited),
            ),
            type = ZashiMessageState.Type.WARNING,
            hiddenText = styledStringResource(R.string.incomplete_deposit_check_status),
        )
    }
}

private fun payoutWarning(report: UnconfirmedPayout): ZashiMessageState {
    val paid = report.executedAmountOut ?: return unconfirmedPayout()
    val asset = report.destinationAsset
    return payoutComparison(paid, report.requiredAmount, asset.tokenTicker)
}

internal fun payoutComparison(paid: BigDecimal, required: BigDecimal, ticker: String): ZashiMessageState {
    val emphasis = StyledStringStyle(color = StringResourceColor.WARNING, fontWeight = FontWeight.Bold)
    return ZashiMessageState(
        title = stringRes(R.string.private_payout_unconfirmed),
        text = styledStringResource(
            R.string.private_payout_short,
            StyledStringStyle(StringResourceColor.WARNING),
            stringResByCurrencyNumber(paid, ticker, AFTER, minDecimals = 0).withStyle(emphasis),
            stringResByCurrencyNumber(required, ticker, AFTER, minDecimals = 0).withStyle(emphasis),
        ),
        type = ZashiMessageState.Type.WARNING,
        hiddenText = styledStringResource(R.string.private_payout_unconfirmed_detail),
    )
}

internal fun unconfirmedPayout() =
    ZashiMessageState(
        title = stringRes(R.string.private_payout_unconfirmed),
        text = styledStringResource(R.string.private_payout_unconfirmed_detail),
        type = ZashiMessageState.Type.WARNING,
    )
