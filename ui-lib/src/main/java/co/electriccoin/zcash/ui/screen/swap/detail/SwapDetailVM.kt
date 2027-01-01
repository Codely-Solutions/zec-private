package co.electriccoin.zcash.ui.screen.swap.detail

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import co.electriccoin.zcash.ui.common.repository.refundHash
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.mapper.payoutFeedback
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
                val incoming = swapData.savedMetadata?.takeIf {
                    it.destination is ZecSimpleSwapAsset && !it.hasFundingReservation &&
                        it.depositAddress == args.depositAddress
                }
                val conflict = swapData.conflictingRefund(incoming)
                val refreshable = conflict || swapData.data.hasIdleRefund(args.depositAddress) ||
                    getSwapMessage.canRefreshReport(swapData.status, swapData.savedWarning(args.depositAddress))
                val conflictSupport = if (conflict) getSwapMessage.supportButton(supportAction()) else null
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
                    depositTo = incoming?.let { saved ->
                        TransactionDetailInfoRowState(
                            title = stringRes(R.string.private_past_deposit),
                            message = stringResByAddress(saved.depositAddress, Ellipsize.NONE),
                            trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                            onClick = copyDisplayed(saved.depositAddress),
                        )
                    },
                    originalDeadline = incoming?.originalDepositDeadline?.let { deadline ->
                        TransactionDetailInfoRowState(
                            title = stringRes(R.string.private_original_deposit_deadline),
                            message = StringResource.ByDeadline(deadline.atZone(ZoneId.systemDefault())).withStyle(),
                        )
                    },
                    minimumDeposit = swapData.minimumRow(incoming),
                    refundAddress = swapData.verifiedRefund(incoming)?.let { address ->
                        TransactionDetailInfoRowState(
                            title = stringRes(R.string.swapToZec_refundAddress),
                            message = stringResByAddress(address, Ellipsize.NONE),
                            trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                            onClick = copyDisplayed(address),
                        )
                    },
                    refresh = if (swapData.error == null && refreshable) {
                        ButtonState(
                            text = stringRes(R.string.private_refresh_swap),
                            isEnabled = !swapData.data.checkingPayout,
                            style = ButtonStyle.SECONDARY,
                            onClick = { swapData.handle.requestReload() },
                        )
                    } else null,
                    recipient = createRecipientState(swapData),
                    outputDetail = createOutputDetail(swapData),
                    maxSlippage = createSlippageState(swapData),
                    timestamp = swapData.updateTimeRow(),
                    refundConflict = conflict,
                    message = if (conflict) {
                        co.electriccoin.zcash.ui.common.mapper.refundConflictMessage()
                    } else getSwapMessage.getMessage(
                        swapData.status,
                        refreshFailed = swapData.error != null,
                        originalMinimum = incoming?.originalMinimumDeposit,
                        savedWarning = swapData.savedWarning(args.depositAddress),
                        savedStatus = swapData.savedMetadata
                            ?.takeIf { it.depositAddress == args.depositAddress }?.status,
                    ),
                    errorFooter = mapper.createTransactionDetailErrorFooter(swapData.error).takeUnless { hasDetails },
                    infoFooter = swapData.data.payoutFeedback() ?: when {
                        hasDetails && swapData.error != null -> stringRes(R.string.private_swap_refresh_unavailable)
                        hasDetails && swapData.isLoading -> stringRes(R.string.private_swap_refreshing)
                        swapData.savedMetadata?.hasFundingReservation == true -> null
                        swapData.status?.status == PENDING -> stringRes(R.string.deposits_info)
                        else -> null
                    },
                    offlineSupport = conflictSupport?.takeIf { swapData.error != null }
                        ?: offlineSupport(swapData),
                    primaryButton = if (conflict && swapData.error == null) {
                        conflictSupport
                    } else createPrimaryButtonState(swapData, swapData.error),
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
                            copy = ::copyDisplayed,
                        ) + co.electriccoin.zcash.ui.screen.transactiondetail.explorerLinks(
                            chain = status.destinationAsset.blockchain.chainTicker,
                            ids = status.destinationTransactionIds,
                            label = stringRes(R.string.private_explorer_destination, status.destinationAsset.chainName),
                            testnet = testnet,
                            router = navigationRouter,
                            copy = ::copyDisplayed,
                        )
                    }.orEmpty(),
                    refundedAmount = swapData.refundRow(),
                    donationBasisZec = swapData.status?.takeIf {
                        !conflict && it.status == SUCCESS && it.destinationAsset.tokenTicker == "ZEC"
                    }?.executedAmountOut?.takeIf { it.signum() > 0 }?.toPlainString(),
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, kotlin.time.Duration.ZERO),
                initialValue = null
            )

    private fun supportAction(): () -> Unit = object : () -> Unit {
        override fun invoke() {
            val (entry, current) = captureDetailVisit?.invoke() ?: return
            val active = {
                val shown = state.value
                current() && viewModelScope.isActive &&
                    (shown?.primaryButton?.onClick === this || shown?.offlineSupport?.onClick === this)
            }
            navigationRouter.navigateFromVisit(entry, active) {
                NavigationCommand.Forward(listOf(SwapSupportArgs(args.depositAddress)))
            }
        }
    }

    private fun createOutputDetail(swapData: SwapData): TransactionDetailInfoRowState {
        val live = swapData.status
        val saved = swapData.savedMetadata?.takeIf {
            live == null && it.status == INCOMPLETE_DEPOSIT && it.depositAddress == args.depositAddress &&
                !it.payoutUnconfirmed && it.amountOutFormatted.signum() > 0
        }
        val amount = live?.quotedAmountOut ?: saved?.amountOutFormatted
        val ticker = live?.destinationAsset?.tokenTicker ?: saved?.destination?.tokenTicker
        return TransactionDetailInfoRowState(
            title = stringRes(
                if (saved == null) R.string.private_quoted_output else R.string.private_swap_saved_output
            ),
            message = if (amount != null && ticker != null) {
                stringResByCurrencyNumber(amount, ticker).withStyle()
            } else {
                null
            }
        )
    }

    private fun createRecipientState(swapData: SwapData): TransactionDetailInfoRowState {
        val destinationAddress = swapData.data.recipientAddress
        return TransactionDetailInfoRowState(
            title = stringRes(R.string.swapAndPay_recipient),
            message = destinationAddress?.let { stringResByAddress(it, Ellipsize.NONE) },
            trailingIcon = destinationAddress?.let { R.drawable.ic_transaction_detail_info_copy },
            onClick = destinationAddress?.let { address -> copyDisplayed(address) }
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
        return getSwapMessage.savedButton(saved.status, live, saved.payoutUnconfirmed, supportAction())
    }

    private fun createPrimaryButtonState(
        swapData: SwapData,
        error: Exception?
    ): ButtonState? {
        if (swapData.error != null && (swapData.status != null || swapData.savedMetadata != null)) {
            return ButtonState(
                text = stringRes(
                    if (swapData.data.offlineDeposit(args.depositAddress) != null ||
                        getSwapMessage.canRefreshReport(swapData.status, swapData.savedWarning(args.depositAddress))
                    ) {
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
            swapData.status?.takeIf { it.depositAddress.address == args.depositAddress }?.let {
                getSwapMessage.getButton(it, supportAction())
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
            ticker = swapData.headlineTicker(),
            amount = swapData.headlineAmount(),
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
            REFUNDED -> stringRes(R.string.swapAndPay_refundTitle)
            FAILED -> stringRes(R.string.swapStatus_swapFailed)
            null -> null
        }

    private fun onBack() = navigationRouter.back()

    internal var captureDetailVisit: HistoryVisit? = null

    private fun copyDisplayed(value: String): () -> Unit = object : () -> Unit {
        override fun invoke() {
            val current = state.value ?: return
            if (captureDetailVisit?.invoke()?.second?.invoke() != true) return
            val displayed = current.depositTo?.onClick === this || current.recipient.onClick === this ||
                current.refundAddress?.onClick === this || current.explorerLinks.any { it.onCopy === this }
            if (viewModelScope.isActive && displayed) copyToClipboard(value)
        }
    }
}

private fun SwapData.conflictingRefund(incoming: TransactionSwapMetadata?): Boolean {
    val approved = incoming?.approvedRefundHash ?: return false
    val reported = status?.takeIf { it.depositAddress.address == incoming.depositAddress }?.refundHash()
    return co.electriccoin.zcash.ui.common.repository.refundConflict(
        approved, reported, incoming.refundAddressConflict, status?.status ?: incoming.status,
        status?.refundedFormatted ?: data.refund
    )
}

private fun SwapData.verifiedRefund(incoming: TransactionSwapMetadata?): String? {
    val approved = incoming?.approvedRefundHash ?: return null
    return status?.takeIf { error == null && it.depositAddress.address == incoming.depositAddress }
        ?.refundAddress?.address?.takeIf { it.isNotBlank() && paymentRecipientHash(it) == approved }
}

private fun SwapData.minimumRow(incoming: TransactionSwapMetadata?): TransactionDetailInfoRowState? {
    val original = incoming?.originalMinimumDeposit
    if (original != null) {
        return TransactionDetailInfoRowState(
            title = stringRes(R.string.private_original_minimum),
            message = stringResByCurrencyNumber(
                original, incoming.origin.tokenTicker, minDecimals = 0, maxDecimals = original.scale().coerceAtLeast(0),
            ).withStyle()
        )
    }
    // Older records have only the provider's current report.
    val live = status?.takeIf { error == null && it.destinationAsset.isZCashAsset }
    return live?.minimumAmountIn?.let { amount ->
        TransactionDetailInfoRowState(
            title = stringRes(R.string.private_minimum_deposit),
            message = stringResByCurrencyNumber(
                amount, live.originAsset.tokenTicker, minDecimals = 0, maxDecimals = live.originAsset.decimals,
            ).withStyle()
        )
    }
}

private fun SwapData.updateTimeRow(): TransactionDetailInfoRowState {
    val report = status
    val updated = report?.statusUpdatedAt
    val savedReport = savedMetadata?.lastDatedReport
    val label = when {
        updated != null -> R.string.private_swap_provider_update
        report != null -> R.string.private_swap_quote_created
        savedReport != null -> R.string.private_swap_dated_report
        else -> R.string.private_swap_saved_update
    }
    val date = updated ?: report?.timestamp ?: savedReport ?: savedMetadata?.lastUpdated
    return TransactionDetailInfoRowState(
        title = stringRes(label),
        message = date?.atZone(ZoneId.systemDefault())?.let { stringResByDateTime(it, true).withStyle() },
    )
}

private fun SwapData.isOutgoingAttempt() = savedMetadata?.hasFundingReservation == true

private fun SwapData.savedPendingLabel() = when {
    status == null && savedMetadata?.unverifiedPayment == true -> stringRes(R.string.private_payment_unverified)
    savedMetadata?.fundingNotSubmitted == true -> stringRes(R.string.private_swap_funding_not_sent)
    else -> null
}

private val SwapData.refunded get() = (status?.status ?: savedMetadata?.status) == REFUNDED

private val SwapData.originTicker get() = status?.originAsset?.tokenTicker ?: savedMetadata?.origin?.tokenTicker

private fun SwapData.savedWarning(address: String) =
    savedMetadata?.let { it.depositAddress == address && it.payoutUnconfirmed } == true

private val SwapData.unknownPayout: Boolean
    get() = when (status) {
        null -> savedMetadata?.payoutUnconfirmed == true
        is UnconfirmedPayout -> status.executedAmountOut == null
        else -> false
    }

private fun SwapData.headlineTicker(): String = when {
    unknownPayout -> ""
    refunded -> originTicker.takeIf { data.refund != null }.orEmpty()
    else -> status?.destinationAsset?.tokenTicker ?: savedMetadata?.destination?.tokenTicker.orEmpty()
}

private fun SwapData.headlineAmount(): StringResource? = when {
    unknownPayout ->
        stringRes(R.string.private_swap_status_unavailable)
    refunded -> data.refund?.let { stringResByNumber(it) } ?: stringRes(R.string.private_swap_status_unavailable)
    else -> (status?.amountOutFormatted ?: savedMetadata?.amountOutFormatted?.takeIf { it.signum() > 0 })
        ?.let { stringResByNumber(it) }
}

private fun SwapData.refundRow(): TransactionDetailInfoRowState? {
    val amount = data.refund
    val ticker = originTicker
    if (amount == null || ticker == null) return null
    return TransactionDetailInfoRowState(
        title = stringRes(R.string.swapAndPay_refundedAmount),
        message = stringResByCurrencyNumber(amount = amount, ticker = ticker).withStyle(),
    )
}
