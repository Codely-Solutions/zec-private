package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.settlementStatus
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import co.electriccoin.zcash.ui.common.model.isZCashAsset
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.ActivityDetailUnavailableException
import co.electriccoin.zcash.ui.common.usecase.ReloadHandle
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.component.SwapTokenAmountState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDateTime
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.util.isServiceUnavailable
import io.ktor.client.plugins.ResponseException
import java.time.Instant
import java.time.ZoneId

internal fun SwapQuoteStatusData.settlementCheckButton(reloadHandle: ReloadHandle): ButtonState? {
    val accepted = status?.settlementStatus { savedMetadata?.executedAmountOut } ?: savedMetadata?.status
    val confirmedNoDeposit = savedMetadata?.fundingNotSubmitted == true && status?.originTransactionIds.isNullOrEmpty()
    val canRecheck = accepted == SwapStatus.FAILED || accepted == SwapStatus.EXPIRED ||
        accepted == SwapStatus.PAYMENT_SHORTFALL
    if (isLoading || confirmedNoDeposit || !canRecheck) return null
    return ButtonState(
        text = stringRes(R.string.private_swap_check_status),
        onClick = { reloadHandle.requestReload() },
        style = ButtonStyle.SECONDARY,
    )
}

class CommonTransactionDetailMapper {
    fun createBookmarkButton(bookmarked: Boolean, onClick: () -> Unit) = IconButtonState(
        icon = if (bookmarked) {
            R.drawable.ic_transaction_detail_bookmark
        } else {
            R.drawable.ic_transaction_detail_no_bookmark
        },
        contentDescription = stringRes(
            if (bookmarked) co.electriccoin.zcash.ui.design.R.string.accessibility_remove_bookmark
            else co.electriccoin.zcash.ui.design.R.string.accessibility_add_bookmark,
        ),
        hapticFeedbackType = if (bookmarked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
        onClick = onClick,
    )

    fun createLocalTransactionTiming(transaction: Transaction) =
        createTransactionDetailTimestamp(
            transaction.timestamp,
            missingTime = when (transaction) {
                is SendTransaction.Failed, is ReceiveTransaction.Failed, is ShieldTransaction.Failed ->
                    R.string.swapAndPay_status_failed
                is SendTransaction.Pending, is ReceiveTransaction.Pending, is ShieldTransaction.Pending ->
                    R.string.transactionHistory_pending
                is SendTransaction.Success, is ReceiveTransaction.Success, is ShieldTransaction.Success ->
                    R.string.swapAndPay_status_success
            }
        )

    fun createTransactionDetailTimestamp(
        timestamp: Instant?,
        missingTime: Int = R.string.transactionHistory_pending,
    ) = timestamp
        ?.atZone(ZoneId.systemDefault())
        ?.let { stringResByDateTime(zonedDateTime = it, useFullFormat = true) }
        ?: stringRes(missingTime)

    fun createTransactionDetailErrorFooter(error: Exception?): ErrorFooter? {
        if (error == null) return null
        val isServiceUnavailableError = error is ResponseException && error.response.status.isServiceUnavailable()
        return when {
            error is ActivityDetailUnavailableException -> ErrorFooter(
                title = stringRes(R.string.private_activity_details_unavailable),
                subtitle = stringRes(R.string.private_activity_details_return),
            )
            isServiceUnavailableError -> ErrorFooter(
                title = stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_laterTitle),
                subtitle = stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_laterDesc),
            )
            else -> ErrorFooter(
                title = stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_retryTitle),
                subtitle = stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_retryDesc),
            )
        }
    }

    fun createTransactionDetailErrorButtonState(
        error: Exception?,
        reloadHandle: ReloadHandle,
        hasSavedDetails: Boolean = false,
    ): ButtonState? {
        val isServiceUnavailableError = error is ResponseException && error.response.status.isServiceUnavailable()

        return if (error is ActivityDetailUnavailableException || (isServiceUnavailableError && !hasSavedDetails)) {
            null
        } else {
            ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                onClick = { reloadHandle.requestReload() },
                style = if (hasSavedDetails) ButtonStyle.SECONDARY else ButtonStyle.DESTRUCTIVE1
            )
        }
    }

    fun createTransactionDetailQuoteHeaderState(
        swap: SwapQuoteStatus?,
        originAsset: SwapAsset?,
        destinationAsset: SwapAsset?,
        savedMetadata: TransactionSwapMetadata? = null,
    ): SwapQuoteHeaderState {
        if (swap == null || originAsset == null || destinationAsset == null) {
            return SwapQuoteHeaderState(null, null)
        }
        val savedOutput = (savedMetadata?.executedAmountOut ?: savedMetadata?.legacySuccessfulOutput)
            .takeIf { swap.executedAmountOut == null }
        val outputLabel = when {
            swap.executedAmountOut != null -> R.string.private_provider_output
            savedMetadata?.executedAmountOut != null -> R.string.private_saved_provider_output
            savedOutput != null -> R.string.private_swap_saved_output
            else -> R.string.private_quoted_output
        }
        return SwapQuoteHeaderState(
            from =
                SwapTokenAmountState(
                    bigIcon = originAsset.swapQuoteTokenIcon(),
                    smallIcon = originAsset.swapQuoteChainIcon(isShielded = true),
                    amount = stringResByNumber(swap.amountInFormatted),
                    fiatAmount = swap.amountInUsd?.let {
                        stringResByDynamicCurrencyNumber(it, FiatCurrency.USD.symbol)
                    },
                    token = stringRes(originAsset.tokenTicker),
                    chain = originAsset.chainName
                ),
            to =
                SwapTokenAmountState(
                    bigIcon = destinationAsset.swapQuoteTokenIcon(),
                    smallIcon =
                        destinationAsset.swapQuoteChainIcon(
                            isShielded = swap.destinationAddress is ZcashShieldedSwapAddress
                        ),
                    amount = stringResByNumber(savedOutput ?: swap.amountOutFormatted),
                    fiatAmount = swap.amountOutUsd.takeIf { savedOutput == null }?.let {
                        stringResByDynamicCurrencyNumber(it, FiatCurrency.USD.symbol)
                    },
                    token = stringRes(destinationAsset.tokenTicker),
                    chain = destinationAsset.chainName + stringRes(" · ") + stringRes(outputLabel)
                )
        )
    }
}

/**
 * The "big" token icon for a swap quote row: ZEC assets use the dedicated round ZEC artwork; every
 * other asset uses its own [SwapAsset.tokenIcon].
 */
internal fun SwapAsset.swapQuoteTokenIcon(): ImageResource =
    if (isZCashAsset) imageRes(R.drawable.ic_zec_round_full) else tokenIcon

/**
 * The "small" chain icon for a swap quote row: ZEC assets use the shielded vs transparent ZEC chain
 * artwork depending on [isShielded]; every other asset uses its own [SwapAsset.chainIcon].
 */
internal fun SwapAsset.swapQuoteChainIcon(isShielded: Boolean): ImageResource =
    if (isZCashAsset) {
        imageRes(
            if (isShielded) {
                co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded
            } else {
                co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded
            }
        )
    } else {
        chainIcon
    }
