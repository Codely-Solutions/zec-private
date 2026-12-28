package co.electriccoin.zcash.ui.screen.swap.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.model.SwapStatus.EXPIRED
import co.electriccoin.zcash.ui.common.model.SwapStatus.FAILED
import co.electriccoin.zcash.ui.common.model.SwapStatus.INCOMPLETE_DEPOSIT
import co.electriccoin.zcash.ui.common.model.SwapStatus.PENDING
import co.electriccoin.zcash.ui.common.model.SwapStatus.PROCESSING
import co.electriccoin.zcash.ui.common.model.SwapStatus.REFUNDED
import co.electriccoin.zcash.ui.common.model.SwapStatus.SUCCESS
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.isZCashAsset
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetReloadableSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.SwapData
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByDateTime
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.CommonTransactionDetailMapper
import co.electriccoin.zcash.ui.screen.transactiondetail.HistoryVisit
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailHeaderState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState.Mode
import java.time.ZoneId
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive

class SwapDetailVM(
    getReloadableSwapQuote: GetReloadableSwapQuoteUseCase,
    private val args: SwapDetailArgs,
    private val navigationRouter: NavigationRouter,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val mapper: CommonTransactionDetailMapper,
    private val getSwapMessage: SwapSupportMapper,
) : ViewModel() {
    val state: StateFlow<SwapDetailState?> =
        getReloadableSwapQuote
            .observe(args.depositAddress)
            .map { swapData ->
                val hasDetails = swapData.status != null || swapData.savedMetadata != null
                SwapDetailState(
                    transactionHeader = createTransactionHeaderState(swapData),
                    quoteHeader =
                        mapper
                            .createTransactionDetailQuoteHeaderState(
                                swap = swapData.status,
                                originAsset = swapData.status?.originAsset,
                                destinationAsset = swapData.status?.destinationAsset
                            ),
                    status =
                        TransactionDetailSwapStatusRowState(
                            title = stringRes(
                                if (hasDetails && (swapData.status == null || swapData.error != null)) {
                                    R.string.private_swap_saved_status
                                } else {
                                    R.string.swapAndPay_status
                                }
                            ),
                            status = swapData.status?.status ?: swapData.savedMetadata?.status,
                            mode = if (swapData.isOutgoingAttempt()) Mode.SWAP_FROM_ZEC else Mode.SWAP_INTO_ZEC,
                            pendingLabel = swapData.savedPendingLabel(),
                        ),
                    depositTo = swapData.savedMetadata?.takeIf {
                        it.destination is ZecSimpleSwapAsset && !it.hasFundingReservation &&
                            it.depositAddress == args.depositAddress
                    }?.let { saved ->
                        TransactionDetailInfoRowState(
                            title = stringRes(R.string.private_past_deposit),
                            message = stringResByAddress(saved.depositAddress, Ellipsize.NONE),
                            trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                            onClick = copyAddress(saved.depositAddress, deposit = true),
                        )
                    },
                    minimumDeposit = swapData.status?.takeIf { swapData.error == null }?.let { report ->
                        if (report.destinationAsset.isZCashAsset) report.minimumAmountIn?.let { amount ->
                            TransactionDetailInfoRowState(
                                title = stringRes(R.string.private_minimum_deposit),
                                message = stringResByCurrencyNumber(
                                    amount, report.originAsset.tokenTicker, minDecimals = 0,
                                    maxDecimals = report.originAsset.decimals,
                                ).withStyle()
                            )
                        } else null
                    },
                    refresh = if (swapData.error == null &&
                        (getSwapMessage.canRefresh(swapData.status?.status) ||
                            swapData.data.hasIdleRefund(args.depositAddress))
                    ) {
                        ButtonState(
                            text = stringRes(R.string.private_refresh_swap),
                            style = ButtonStyle.SECONDARY,
                            onClick = { swapData.handle.requestReload() },
                        )
                    } else null,
                    recipient = createRecipientState(swapData),
                    totalFees = createQuotedOutputState(swapData),
                    maxSlippage = createSlippageState(swapData),
                    timestamp =
                        TransactionDetailInfoRowState(
                            title = stringRes(
                                if (swapData.status == null && hasDetails) {
                                    R.string.private_swap_saved_update
                                } else {
                                    R.string.transactionHistory_timestamp
                                }
                            ),
                            message =
                                (swapData.status?.timestamp ?: swapData.savedMetadata?.lastUpdated)
                                    ?.atZone(ZoneId.systemDefault())
                                    ?.let {
                                        stringResByDateTime(
                                            zonedDateTime = it,
                                            useFullFormat = true
                                        )
                                    }?.withStyle(),
                        ),
                    message = getSwapMessage.getMessage(
                        swapData.status,
                        refreshFailed = swapData.error != null,
                        savedStatus = swapData.savedMetadata
                            ?.takeIf { it.depositAddress == args.depositAddress }?.status,
                    ),
                    errorFooter = mapper.createTransactionDetailErrorFooter(swapData.error).takeUnless { hasDetails },
                    infoFooter = when {
                        hasDetails && swapData.error != null -> stringRes(R.string.private_swap_refresh_unavailable)
                        hasDetails && swapData.isLoading -> stringRes(R.string.private_swap_refreshing)
                        swapData.savedMetadata?.hasFundingReservation == true -> null
                        swapData.status?.status == PENDING -> stringRes(R.string.deposits_info)
                        else -> null
                    },
                    offlineSupport = offlineSupport(swapData),
                    primaryButton = createPrimaryButtonState(swapData, swapData.error),
                    onBack = ::onBack,
                    showLiveDetails = swapData.status != null || !hasDetails && swapData.error == null,
                    explorerLinks = swapData.status?.let { status ->
                        val testnet = co.electriccoin.zcash.ui.common.model.VersionInfo.NETWORK ==
                            cash.z.ecc.android.sdk.model.ZcashNetwork.Testnet
                        co.electriccoin.zcash.ui.screen.transactiondetail.explorerLinks(
                            chain = status.originAsset.blockchain.chainTicker,
                            ids = status.originTransactionIds,
                            label = stringRes(R.string.private_explorer_deposit, status.originAsset.chainName),
                            testnet = testnet,
                            router = navigationRouter,
                            copy = ::copySwapId,
                        ) + co.electriccoin.zcash.ui.screen.transactiondetail.explorerLinks(
                            chain = status.destinationAsset.blockchain.chainTicker,
                            ids = status.destinationTransactionIds,
                            label = stringRes(R.string.private_explorer_destination, status.destinationAsset.chainName),
                            testnet = testnet,
                            router = navigationRouter,
                            copy = ::copySwapId,
                        )
                    }.orEmpty(),
                    refundedAmount = swapData.refundRow(),
                    donationBasisZec = swapData.status?.takeIf {
                        it.status == SUCCESS && it.destinationAsset.tokenTicker == "ZEC"
                    }?.executedAmountOut?.takeIf { it.signum() > 0 }?.toPlainString(),
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private fun onContactSupport(depositAddress: String) {
        navigationRouter.forward(SwapSupportArgs(depositAddress))
    }

    private fun createQuotedOutputState(swapData: SwapData): TransactionDetailInfoRowState =
        TransactionDetailInfoRowState(
            title = stringRes(R.string.private_quoted_output),
            message =
                swapData.status?.let {
                    stringResByCurrencyNumber(
                        amount = it.quotedAmountOut,
                        ticker = it.destinationAsset.tokenTicker
                    )
                }?.withStyle()
        )

    private fun createRecipientState(swapData: SwapData): TransactionDetailInfoRowState {
        val destinationAddress = swapData.data.recipientAddress
        return TransactionDetailInfoRowState(
            title = stringRes(R.string.swapAndPay_recipient),
            message = destinationAddress?.let { stringResByAddress(it) },
            trailingIcon = destinationAddress?.let { R.drawable.ic_transaction_detail_info_copy },
            onClick = destinationAddress?.let { address -> copyAddress(address) }
        )
    }

    private fun createSlippageState(swapData: SwapData): TransactionDetailInfoRowState =
        TransactionDetailInfoRowState(
            title =
                if (swapData.status?.isSlippageRealized == true) {
                    stringRes(R.string.swapAndPay_executedSlippage)
                } else {
                    stringRes(R.string.swapAndPay_maxSlippageTitle)
                },
            message =
                swapData.status
                    ?.maxSlippage
                    ?.let {
                        stringResByNumber(it, 0) + stringRes("%")
                    }?.withStyle(),
        )

    private fun offlineSupport(data: SwapData): ButtonState? {
        val live = data.status
        val saved = data.savedMetadata?.takeIf {
            (data.error != null || data.data.hasIdleRefund(args.depositAddress)) &&
                it.depositAddress == args.depositAddress &&
                (live == null || live.depositAddress.address == args.depositAddress)
        } ?: return null
        return getSwapMessage.savedButton(live?.status ?: saved.status, saved.depositAddress) { address ->
            if (captureDetailVisit?.invoke()?.second?.invoke() == true && viewModelScope.isActive) {
                onContactSupport(address)
            }
        }
    }

    private fun createPrimaryButtonState(
        swapData: SwapData,
        error: Exception?
    ): ButtonState? {
        if (swapData.error != null && (swapData.status != null || swapData.savedMetadata != null)) {
            return ButtonState(
                text = stringRes(
                    if (getSwapMessage.canRefresh(swapData.status?.status)) {
                        R.string.private_refresh_swap
                    } else {
                        co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain
                    }
                ),
                onClick = { swapData.handle.requestReload() },
                style = ButtonStyle.SECONDARY,
            )
        }
        val supportButton =
            getSwapMessage.getButton(swapData.status) {
                onContactSupport(it)
            }
        return when {
            supportButton != null -> {
                supportButton
            }

            swapData.error != null && swapData.status == null -> {
                mapper.createTransactionDetailErrorButtonState(
                    error = error,
                    reloadHandle = swapData.handle
                )
            }

            else -> {
                null
            }
        }
    }

    private fun createTransactionHeaderState(swapData: SwapData): TransactionDetailHeaderState =
        TransactionDetailHeaderState(
            title = createHeaderTitle(swapData),
            ticker = swapData.status?.destinationAsset?.tokenTicker
                ?: swapData.savedMetadata?.destination?.tokenTicker.orEmpty(),
            amount =
                (swapData.status?.amountOutFormatted
                    ?: swapData.savedMetadata?.amountOutFormatted?.takeIf { it.signum() > 0 })
                    ?.let { stringResByNumber(it) },
            icons =
                listOf(
                    swapData.status
                        ?.originAsset
                        ?.tokenIcon ?: swapData.savedMetadata?.origin?.tokenIcon ?: loadingImageRes(),
                    imageRes(if (swapData.savedMetadata?.hasFundingReservation == true) {
                        R.drawable.ic_transaction_sent
                    } else {
                        R.drawable.ic_transaction_received
                    }),
                    swapData.status?.destinationAsset?.tokenIcon ?: swapData.savedMetadata?.destination?.tokenIcon
                        ?: imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                ),
        )

    private fun createHeaderTitle(swapData: SwapData): StringResource? =
        when (swapData.status?.status ?: swapData.savedMetadata?.status) {
            EXPIRED -> stringRes(R.string.swapStatus_swapExpired)
            PENDING -> swapData.savedPendingLabel() ?: stringRes(
                if (swapData.isOutgoingAttempt()) R.string.swapAndPay_status_pending
                else R.string.swapAndPay_status_pendingDeposit
            )
            INCOMPLETE_DEPOSIT -> stringRes(R.string.swapStatus_swapIncomplete)
            PROCESSING -> stringRes(R.string.swapToZec_swapProcessing)
            SUCCESS ->
                stringRes(
                    if (swapData.status == null) {
                        R.string.private_swap_saved_output
                    } else if (swapData.status.executedAmountOut != null) {
                        R.string.private_provider_output
                    } else {
                        R.string.private_estimated_output
                    }
                )
            REFUNDED -> stringRes(R.string.swapStatus_swapRefunded)
            FAILED -> stringRes(R.string.swapStatus_swapFailed)
            null -> null
        }

    private fun onBack() = navigationRouter.back()

    internal var captureDetailVisit: HistoryVisit? = null

    private fun copySwapId(id: String): () -> Unit = object : () -> Unit {
        override fun invoke() {
            if (captureDetailVisit?.invoke()?.second?.invoke() != true) return
            val displayed = state.value?.explorerLinks?.any { it.onCopy === this } == true
            if (viewModelScope.isActive && displayed) copyToClipboard(id)
        }
    }

    private fun copyAddress(address: String, deposit: Boolean = false): () -> Unit = object : () -> Unit {
        override fun invoke() {
            val current = state.value ?: return
            if (captureDetailVisit?.invoke()?.second?.invoke() != true) return
            val row = if (deposit) current.depositTo else current.recipient
            if (viewModelScope.isActive && row?.onClick === this) copyToClipboard(address)
        }
    }
}

private fun SwapData.isOutgoingAttempt() = savedMetadata?.hasFundingReservation == true

private fun SwapData.savedPendingLabel() = when {
    status == null && savedMetadata?.unverifiedPayment == true -> stringRes(R.string.private_payment_unverified)
    savedMetadata?.fundingNotSubmitted == true -> stringRes(R.string.private_swap_funding_not_sent)
    else -> null
}

private fun SwapData.refundRow(): TransactionDetailInfoRowState? {
    val amount = data.refund
    val ticker = status?.originAsset?.tokenTicker ?: savedMetadata?.origin?.tokenTicker
    if (amount == null || ticker == null) return null
    return TransactionDetailInfoRowState(
        title = stringRes(R.string.swapAndPay_refundedAmount),
        message = stringResByCurrencyNumber(amount = amount, ticker = ticker).withStyle(),
    )
}
