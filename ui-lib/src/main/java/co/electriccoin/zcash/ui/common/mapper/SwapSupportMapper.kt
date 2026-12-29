package co.electriccoin.zcash.ui.common.mapper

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

class SwapSupportMapper {
    fun getMessage(
        quoteStatus: SwapQuoteStatus?,
        refreshFailed: Boolean = false,
        savedStatus: SwapStatus? = null,
        savedWarning: Boolean = false,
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

            SwapStatus.INCOMPLETE_DEPOSIT -> {
                if (refreshFailed) unverifiedDeposit() else createIncompleteDepositMessage(quoteStatus)
            }

            SwapStatus.PROCESSING -> {
                if (quoteStatus is UnconfirmedPayout) {
                    unconfirmedPayout()
                } else if (!refreshFailed && quoteStatus.processingNotice() == ProcessingNotice.NO_UPDATE) {
                    ZashiMessageState(
                        title = stringRes(R.string.swapToZec_swapProcessing),
                        text = styledStringResource(R.string.swapAndPay_processingMsg),
                        type = ZashiMessageState.Type.INFO,
                    )
                } else {
                    null
                }
            }

            SwapStatus.PENDING,
            SwapStatus.SUCCESS -> null
            null -> when {
                savedWarning -> unconfirmedPayout()
                refreshFailed && savedStatus == SwapStatus.INCOMPLETE_DEPOSIT -> unverifiedDeposit()
                else -> null
            }
        }

    fun getButton(quoteStatus: SwapQuoteStatus?, onSupportClicked: () -> Unit): ButtonState? =
        quoteStatus?.let {
            // Missing update times must not remove access to diagnostics for older swaps.
            val eligible = canRefreshReport(it) || it.processingNotice()?.diagnostics == true
            if (eligible) supportButton(onSupportClicked) else null
        }

    fun savedButton(
        saved: SwapStatus,
        live: SwapQuoteStatus?,
        savedWarning: Boolean,
        onSupportClicked: () -> Unit,
    ): ButtonState? = if (canRefreshReport(live, savedWarning) || live == null && canRefresh(saved)) {
        supportButton(onSupportClicked)
    } else {
        null
    }

    internal fun canRefreshReport(report: SwapQuoteStatus?, savedWarning: Boolean = false) =
        report is UnconfirmedPayout || canRefresh(report?.status) || (report == null && savedWarning)

    private fun canRefresh(status: SwapStatus?) =
        when (status) {
            SwapStatus.INCOMPLETE_DEPOSIT, SwapStatus.REFUNDED, SwapStatus.FAILED, SwapStatus.EXPIRED -> true
            SwapStatus.PROCESSING, SwapStatus.PENDING, SwapStatus.SUCCESS, null -> false
        }

    private fun supportButton(onClick: () -> Unit) =
        ButtonState(
            text = stringRes(R.string.errorPage_action_contactSupport),
            style = ButtonStyle.TERTIARY,
            onClick = onClick
        )

    private fun unverifiedDeposit() =
        ZashiMessageState(
            title = stringRes(R.string.swapAndPay_status_incompleteDeposit),
            text = styledStringResource(R.string.private_deposit_unverified),
            type = ZashiMessageState.Type.WARNING,
        )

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
        val missingAmount = minimum - deposited
        val style =
            StyledStringStyle(
                color = StringResourceColor.WARNING,
                fontWeight = FontWeight.Bold
            )
        return ZashiMessageState(
            stringRes(R.string.swapAndPay_status_incompleteDeposit),
            styledStringResource(
                R.string.transaction_detail_info_incomplete_deposit_message,
                StyledStringStyle(StringResourceColor.WARNING),
                stringResByCurrencyNumber(missingAmount, quoteStatus.originAsset.tokenTicker, minDecimals = 0,
                    maxDecimals = quoteStatus.originAsset.decimals)
                    .withStyle(style),
            ),
            type = ZashiMessageState.Type.WARNING,
            hiddenText = styledStringResource(R.string.incomplete_deposit_check_status),
        )
    }
}

internal fun unconfirmedPayout() =
    ZashiMessageState(
        title = stringRes(R.string.private_payout_unconfirmed),
        text = styledStringResource(R.string.private_payout_unconfirmed_detail),
        type = ZashiMessageState.Type.WARNING,
    )
