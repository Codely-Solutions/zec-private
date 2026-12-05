package co.electriccoin.zcash.ui.screen.swap.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.mapper.savedSwapSupportButton
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus.EXPIRED
import co.electriccoin.zcash.ui.common.model.SwapStatus.FAILED
import co.electriccoin.zcash.ui.common.model.SwapStatus.INCOMPLETE_DEPOSIT
import co.electriccoin.zcash.ui.common.model.SwapStatus.PAYMENT_SHORTFALL
import co.electriccoin.zcash.ui.common.model.SwapStatus.PENDING
import co.electriccoin.zcash.ui.common.model.SwapStatus.PROCESSING
import co.electriccoin.zcash.ui.common.model.SwapStatus.REFUNDED
import co.electriccoin.zcash.ui.common.model.SwapStatus.SUCCESS
import co.electriccoin.zcash.ui.common.model.positiveRefund
import co.electriccoin.zcash.ui.common.model.settlementStatus
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetReloadableSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionDetailByIdUseCase
import co.electriccoin.zcash.ui.common.usecase.SwapData
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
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
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailHeaderState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.toDetailStatusRow
import co.electriccoin.zcash.ui.screen.transactiondetail.settlementCheckButton
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import java.time.ZoneId
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn

class SwapDetailVM(
    getReloadableSwapQuote: GetReloadableSwapQuoteUseCase,
    private val args: SwapDetailArgs,
    private val navigationRouter: NavigationRouter,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val mapper: CommonTransactionDetailMapper,
    private val getSwapMessage: SwapSupportMapper,
    transactionDetails: GetTransactionDetailByIdUseCase,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String,
) : ViewModel() {
    val fundingInWallet = (
        if (args.fundingTxId != null && args.accountKeyId != null) {
            transactionDetails.observeSwapFunding(args.fundingTxId, args.accountKeyId, args.depositAddress)
        } else {
            flowOf(false)
        }
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT), false)

    private val swapRead = getReloadableSwapQuote
        .observe(args.depositAddress, args.accountKeyId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    val state: StateFlow<SwapDetailState?> =
        swapRead
            .combine(appAccess.grant, ::Pair)
            .map { (swapData, grant) ->
                val displayed = swapData.displayedMetadata
                val hasDetails = swapData.status != null || displayed != null
                val recheck = swapData.data.settlementCheckButton(swapData.handle).takeIf { swapData.error == null }
                SwapDetailState(
                    transactionHeader = createTransactionHeaderState(swapData),
                    quoteHeader =
                        mapper
                            .createTransactionDetailQuoteHeaderState(
                                swap = swapData.status,
                                originAsset = swapData.status?.originAsset,
                                destinationAsset = swapData.status?.destinationAsset,
                                savedMetadata = displayed,
                            ),
                    status = swapData.data.toDetailStatusRow(mode = swapData.statusRowMode, metadata = displayed),
                    depositTo =
                        if (hasDetails) {
                            TransactionDetailInfoRowState(
                                title = stringRes(R.string.private_swap_deposit_reference),
                                message = stringResByAddress(args.depositAddress),
                            )
                        } else {
                            null
                        },
                    recipient = createRecipientState(swapData, grant),
                    quotedOutput = createQuotedOutputState(swapData),
                    maxSlippage = createSlippageState(swapData),
                    timestamp =
                        TransactionDetailInfoRowState(
                            title = stringRes(
                                if (swapData.status == null && hasDetails) {
                                    R.string.private_swap_created_at
                                } else {
                                    R.string.transactionHistory_timestamp
                                }
                            ),
                            message =
                                (swapData.status?.timestamp ?: displayed?.lastUpdated)
                                    ?.atZone(ZoneId.systemDefault())
                                    ?.let {
                                        stringResByDateTime(
                                            zonedDateTime = it,
                                            useFullFormat = true
                                        )
                                    }?.withStyle(),
                        ),
                    message = getSwapMessage.getMessage(
                        swapData.status, displayed, swapData.data.isFundingWindowOpen
                    ),
                    errorFooter = mapper.createTransactionDetailErrorFooter(swapData.error).takeUnless { hasDetails },
                    infoFooter = when {
                        hasDetails && swapData.error != null -> stringRes(R.string.private_swap_refresh_unavailable)
                        hasDetails && swapData.isLoading -> stringRes(R.string.private_swap_refreshing)
                        swapData.status?.status == PENDING && displayed?.fundingNotSubmitted != true ->
                            stringRes(R.string.deposits_info)
                        else -> null
                    },
                    primaryButton = recheck ?: createPrimaryButtonState(swapData, swapData.error),
                    supportButton = when {
                        recheck != null -> createPrimaryButtonState(swapData, null)
                        swapData.error != null -> displayed?.savedSwapSupportButton {
                            onContactSupport(it, swapData)
                        }
                        else -> null
                    },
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
                            router = navigationRouter
                        ) + co.electriccoin.zcash.ui.screen.transactiondetail.explorerLinks(
                            chain = status.destinationAsset.blockchain.chainTicker,
                            ids = status.destinationTransactionIds,
                            label = stringRes(R.string.private_explorer_destination, status.destinationAsset.chainName),
                            testnet = testnet,
                            router = navigationRouter
                        )
                    }.orEmpty(),
                    refundedAmount = (displayed?.observedRefundAmount ?: swapData.status?.positiveRefund)
                        ?.let { refund ->
                            val ticker = displayed?.origin?.tokenTicker
                                ?: checkNotNull(swapData.status).originAsset.tokenTicker
                            TransactionDetailInfoRowState(
                                title = stringRes(R.string.swapAndPay_refundedAmount),
                                message = stringResByCurrencyNumber(amount = refund, ticker = ticker).withStyle(),
                            )
                        },
                    donationBasisZec = swapData.status?.takeIf {
                        !swapData.isOutgoing && it.status == SUCCESS && it.destinationAsset.tokenTicker == "ZEC"
                    }?.executedAmountOut?.takeIf { it.signum() > 0 }?.toPlainString(),
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(
                    ANDROID_STATE_FLOW_TIMEOUT, replayExpiration = kotlin.time.Duration.ZERO
                ),
                initialValue = null
            )

    private fun onContactSupport(depositAddress: String, swapData: SwapData) {
        val accountKeyId = args.accountKeyId
            ?: swapData.displayedMetadata?.ownerAccount?.sdkAccount?.accountUuid?.toStorageKeyId()
            ?: return
        navigationRouter.forward(SwapSupportArgs(depositAddress, accountKeyId))
    }

    private val SwapData.mode
        get() = displayedMetadata?.mode ?: status?.mode

    private val SwapData.isOutgoing: Boolean
        get() = mode?.let { it != FLEX_INPUT } == true

    private val SwapData.statusRowMode: TransactionDetailSwapStatusRowState.Mode
        get() = if (isOutgoing) {
            TransactionDetailSwapStatusRowState.Mode.SWAP_FROM_ZEC
        } else {
            TransactionDetailSwapStatusRowState.Mode.SWAP_INTO_ZEC
        }

    private fun createQuotedOutputState(swapData: SwapData): TransactionDetailInfoRowState =
        TransactionDetailInfoRowState(
            title = stringRes(R.string.private_quoted_output),
            message =
                (swapData.displayedMetadata?.quotedAmountOut ?: swapData.status?.quotedAmountOut)?.let {
                    val ticker = swapData.displayedMetadata?.destination?.tokenTicker
                        ?: swapData.status?.destinationAsset?.tokenTicker ?: CURRENCY_TICKER
                    stringResByCurrencyNumber(amount = it, ticker = ticker).withStyle()
                }
        )

    private fun createRecipientState(
        swapData: SwapData,
        grant: AppAccessSession.Grant?,
    ): TransactionDetailInfoRowState {
        val destinationAddress =
            swapData.status
                ?.destinationAddress
                ?.address
        return TransactionDetailInfoRowState(
            title = stringRes(R.string.swapAndPay_recipient),
            message = destinationAddress?.let { stringResByAddress(it) },
            trailingIcon = R.drawable.ic_transaction_detail_info_copy,
            onClick =
                if (destinationAddress != null) {
                    {
                        val ownsDetail = !fundingInWallet.value && swapRead.replayCache.lastOrNull() === swapData
                        if (ownsDetail && appAccess.permits(grant) &&
                            navigationRouter.isForegroundAtEntry(sourceEntryId)
                        ) {
                            copyToClipboard(destinationAddress)
                        }
                    }
                } else {
                    null
                }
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

    private fun createPrimaryButtonState(
        swapData: SwapData,
        error: Exception?
    ): ButtonState? {
        if (swapData.error != null && (swapData.status != null || swapData.displayedMetadata != null)) {
            return ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                onClick = { swapData.handle.requestReload() },
                style = ButtonStyle.SECONDARY,
            )
        }
        val supportButton =
            getSwapMessage.getButton(swapData.status) {
                onContactSupport(it, swapData)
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
                swapData.displayedMetadata?.savedSwapSupportButton { onContactSupport(it, swapData) }
            }
        }
    }

    private fun createTransactionHeaderState(swapData: SwapData): TransactionDetailHeaderState {
        val settlement = swapData.status?.settlementStatus { swapData.displayedMetadata?.executedAmountOut }
            ?: swapData.displayedMetadata?.status
        val showAmount = when (settlement) {
            EXPIRED, REFUNDED, FAILED -> false
            PENDING -> swapData.displayedMetadata?.fundingNotSubmitted != true
            else -> true
        }
        return TransactionDetailHeaderState(
            title = createHeaderTitle(swapData),
            amount = swapData.headlineOutput?.takeIf { showAmount }?.let { stringResByNumber(it) },
            icons =
                listOf(
                    swapData.status
                        ?.originAsset
                        ?.tokenIcon ?: swapData.displayedMetadata?.origin?.tokenIcon ?: loadingImageRes(),
                    imageRes(
                        if (swapData.isOutgoing) R.drawable.ic_transaction_sent else R.drawable.ic_transaction_received
                    ),
                    swapData.status?.destinationAsset?.tokenIcon ?: swapData.displayedMetadata?.destination?.tokenIcon
                        ?: imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                ),
            amountTicker = (swapData.status?.destinationAsset?.tokenTicker
                ?: swapData.displayedMetadata?.destination?.tokenTicker)?.uppercase() ?: CURRENCY_TICKER,
            showAmount = showAmount,
        )
    }

    private fun createHeaderTitle(swapData: SwapData): StringResource? {
        val settlement = swapData.status?.settlementStatus { swapData.displayedMetadata?.executedAmountOut }
            ?: swapData.displayedMetadata?.status
        val paymentTitle = settlement?.takeIf { swapData.mode == EXACT_OUTPUT }?.paymentProgressTitle()
        return paymentTitle ?: when (settlement) {
            EXPIRED -> stringRes(R.string.swapStatus_swapExpired)
            PENDING -> fundingTitle(swapData.isOutgoing, swapData.displayedMetadata?.fundingNotSubmitted == true)
            INCOMPLETE_DEPOSIT -> stringRes(R.string.swapStatus_swapIncomplete)
            PROCESSING -> stringRes(R.string.swapToZec_swapProcessing)
            SUCCESS -> createSuccessfulOutputTitle(swapData)
            PAYMENT_SHORTFALL -> stringRes(R.string.private_payment_shortfall)
            REFUNDED -> stringRes(R.string.swapStatus_swapRefunded)
            FAILED -> stringRes(R.string.swapStatus_swapFailed)
            null -> null
        }
    }

    private fun createSuccessfulOutputTitle(swapData: SwapData): StringResource =
        stringRes(
            when {
                swapData.status?.executedAmountOut != null -> R.string.private_provider_output
                swapData.displayedMetadata?.executedAmountOut != null -> R.string.private_saved_provider_output
                swapData.displayedMetadata?.legacySuccessfulOutput != null -> R.string.private_swap_saved_output
                swapData.status != null || swapData.displayedMetadata?.quotedAmountOut != null ->
                    R.string.private_estimated_output
                else -> R.string.private_swap_saved_output
            }
        )

    private fun onBack() = navigationRouter.back()
}

private val SwapData.headlineOutput
    get() = status?.executedAmountOut
        ?: displayedMetadata?.executedAmountOut
        ?: displayedMetadata?.legacySuccessfulOutput
        ?: status?.amountOutFormatted
        ?: displayedMetadata?.amountOutFormatted?.takeIf { it.signum() > 0 }

private fun SwapStatus.paymentProgressTitle() = when (this) {
    EXPIRED -> stringRes(R.string.swapStatus_paymentExpired)
    INCOMPLETE_DEPOSIT -> stringRes(R.string.swapStatus_paymentIncomplete)
    PROCESSING -> stringRes(R.string.swapStatus_paying)
    REFUNDED -> stringRes(R.string.swapStatus_paymentRefunded)
    FAILED -> stringRes(R.string.swapStatus_paymentFailed)
    else -> null
}

private fun fundingTitle(isOutgoing: Boolean, fundingNotSubmitted: Boolean) = stringRes(
    when {
        fundingNotSubmitted -> R.string.private_swap_funding_not_sent
        isOutgoing -> R.string.private_swap_funding_unconfirmed
        else -> R.string.swapAndPay_status_pendingDeposit
    }
)
