package co.electriccoin.zcash.ui.screen.transactiondetail

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapAddress
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import co.electriccoin.zcash.ui.common.model.isZCashAsset
import co.electriccoin.zcash.ui.common.model.isShieldedPool
import co.electriccoin.zcash.ui.common.model.ZcashTransparentSwapAddress
import co.electriccoin.zcash.ui.common.repository.awaitingDetails
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.usecase.ReloadHandle
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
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

class CommonTransactionDetailMapper {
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

    private fun providerUnavailable(error: Exception?) =
        error is ResponseException && error.response.status.isServiceUnavailable()

    internal fun canRetryStatus(error: Exception?) = error != null && !providerUnavailable(error)

    fun createTransactionDetailErrorFooter(error: Exception?): ErrorFooter? {
        if (error == null) return null

        val isServiceUnavailableError = providerUnavailable(error)

        return ErrorFooter(
            title =
                if (isServiceUnavailableError) {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_laterTitle)
                } else {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_retryTitle)
                },
            subtitle =
                if (isServiceUnavailableError) {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_laterDesc)
                } else {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_retryDesc)
                }
        )
    }

    fun createTransactionDetailErrorButtonState(error: Exception?, reloadHandle: ReloadHandle): ButtonState? {
        val isServiceUnavailableError = providerUnavailable(error)

        return if (isServiceUnavailableError) {
            null
        } else {
            ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                onClick = { reloadHandle.requestReload() },
                style = ButtonStyle.DESTRUCTIVE1
            )
        }
    }

    fun createTransactionDetailQuoteHeaderState(
        swap: SwapQuoteStatus?,
        originAsset: SwapAsset?,
        destinationAsset: SwapAsset?,
        funding: SendTransaction? = null,
    ): SwapQuoteHeaderState {
        if (swap == null || originAsset == null || destinationAsset == null) {
            return SwapQuoteHeaderState(null, null)
        }

        return SwapQuoteHeaderState(
            from =
                SwapTokenAmountState(
                    bigIcon = originAsset.swapQuoteTokenIcon(),
                    smallIcon = originAsset.fundingIcon(swap.depositAddress, funding),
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
                    smallIcon = destinationAsset.swapQuoteChainIcon(swap.destinationAddress),
                    amount = stringResByNumber(swap.amountOutFormatted),
                    fiatAmount = swap.amountOutUsd?.let {
                        stringResByDynamicCurrencyNumber(it, FiatCurrency.USD.symbol)
                    },
                    token = stringRes(destinationAsset.tokenTicker),
                    chain =
                        destinationAsset.chainName + stringRes(" · ") +
                            stringRes(
                                if (swap.executedAmountOut != null) {
                                    R.string.private_provider_output
                                } else {
                                    R.string.private_quoted_output
                                }
                            )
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
 * artwork depending on [address]; every other asset uses its own [SwapAsset.chainIcon].
 */
internal fun SwapAsset.swapQuoteChainIcon(address: SwapAddress): ImageResource =
    if (isZCashAsset) {
        imageRes(
            if (address is ZcashShieldedSwapAddress) {
                co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded
            } else {
                co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded
            }
        )
    } else {
        chainIcon
    }

// Receipt outputs include change. Mixed pools cannot establish which receiver got the deposit.
internal fun SwapAsset.fundingIcon(address: SwapAddress, funding: SendTransaction?): ImageResource? {
    if (!isZCashAsset || address is ZcashTransparentSwapAddress) return swapQuoteChainIcon(address)
    val outputs = funding?.takeUnless { it.overview.awaitingDetails }?.transactionOutputs.orEmpty()
    return when {
        outputs.isEmpty() -> null
        outputs.all { it.pool.isShieldedPool } -> swapQuoteChainIcon(ZcashShieldedSwapAddress(address.address))
        outputs.none { it.pool.isShieldedPool } -> swapQuoteChainIcon(ZcashTransparentSwapAddress(address.address))
        else -> null
    }
}
