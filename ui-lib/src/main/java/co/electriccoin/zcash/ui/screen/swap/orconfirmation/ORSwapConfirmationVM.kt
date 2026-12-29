package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveORSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.design.component.BigIconButtonState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.styledStringResource
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.error.ErrorState
import co.electriccoin.zcash.ui.screen.swap.info.DepositSwapInfoArgs
import co.electriccoin.zcash.ui.screen.swap.quote.minimumDepositInfo
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ORSwapConfirmationVM(
    private val swapRepository: SwapRepository,
    private val cancelSwapQuote: CancelSwapQuoteUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val saveORSwap: SaveORSwapUseCase,
    private val shareQR: ShareQRUseCase,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val _dialogState = MutableStateFlow<ErrorState?>(null)
    val dialogState = _dialogState.asStateFlow()

    private val trackingFailure = ErrorState(
        title = stringRes(R.string.private_swap_tracking_failed_title),
        message = stringRes(R.string.private_swap_tracking_failed),
        positive = ButtonState(
            text = stringRes(R.string.private_swap_fresh_quote),
            onClick = ::dismissTrackingFailure,
        ),
        negative = ButtonState(
            text = stringRes(R.string.swapAndPay_cancelSwap),
            onClick = ::dismissTrackingFailure,
        ),
        onBack = ::dismissTrackingFailure,
    )

    private fun dismissTrackingFailure() {
        if (_dialogState.compareAndSet(trackingFailure, null)) {
            expected?.let { cancelSwapQuote.cancelIncoming(it) }
        }
    }

    val publication = swapRepository.quote
    private val requested = savedState.get<String>("publicationId")
    private val expected = (publication.value as? SwapQuoteData.Success)?.takeIf {
        it.publicationId == requested && it.quote.mode == SwapMode.FLEX_INPUT
    }

    fun owns(value: SwapQuoteData?) =
        expected != null && expected === value && publication.value === expected && expected.incoming?.permits() == true

    // A resumed screen can still hold its last frame while the funding clock restarts.
    internal fun canDisplay(snapshot: ORSwapConfirmationState): Boolean =
        state.value === snapshot && owns(expected) && (!snapshot.fundingEnabled || expected?.canFund() == true)

    fun leaveStale(entryId: String, current: () -> Boolean) {
        navigationRouter.navigateFromVisit(entryId, current) {
            if (owns(publication.value)) null else NavigationCommand.Back
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state: StateFlow<ORSwapConfirmationState?> =
        publication.mapLatest { result ->
            if (!owns(result)) return@mapLatest null
            saveORSwap.persistBeforeFunding(checkNotNull(expected))
            _dialogState.compareAndSet(trackingFailure, null)
            expected.takeIf { owns(result) }
        }
            .combine(flow {
                while (true) {
                    emit(Unit)
                    delay(FUNDING_CLOCK_INTERVAL_MILLIS)
                }
            }) { result, _ -> result }
            .map { result ->
                if (result == null || !owns(result)) return@map null
                val quote = result.quote
                val fundingEnabled = result.canFund()
                ORSwapConfirmationState(
                    fundingEnabled = fundingEnabled,
                    minimumDeposit = if (fundingEnabled) quote.minimumDepositInfo() else null,
                    expiryMessage = if (fundingEnabled) null else stringRes(R.string.private_swap_funding_expired),
                    expiredBackButton = if (fundingEnabled) null else ButtonState(
                        text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
                        onClick = {},
                    ),
                    onExpiredBack = { entryId, isCurrent ->
                        if (owns(result)) {
                            cancelSwapQuote.cancelExpiredFrom(entryId, isCurrent, result)
                        }
                    },
                    onBack = ::onBack,
                    info =
                        IconButtonState(
                            icon = co.electriccoin.zcash.ui.design.R.drawable.ic_info,
                            onClick = ::onInfoClick,
                        ),
                    bigIcon = quote.originAsset.tokenIcon,
                    smallIcon = quote.originAsset.chainIcon,
                    amount = stringResByNumber(quote.amountInFormatted),
                    amountFiat = stringResByDynamicCurrencyNumber(quote.amountInUsd, FiatCurrency.USD.symbol),
                    onAmountClick = { copyFundingValue(result, quote.amountInFormatted.toPlainString()) },
                    qr = quote.depositAddress.address,
                    address = stringResByAddress(quote.depositAddress.address),
                    copyButton =
                        BigIconButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.receive_copy),
                            icon = R.drawable.ic_copy,
                            onClick = { copyFundingValue(result, quote.depositAddress.address) }
                        ),
                    shareButton =
                        BigIconButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.swapToZec_shareQR),
                            icon = R.drawable.ic_qr_code_other,
                            onClick = {},
                        ),
                    onShareFundingQr = { isCurrent -> onShareClick(result, isCurrent) },
                    footer =
                        styledStringResource(
                            R.string.swap_to_zec_footer,
                            styledStringResource(
                                resource = R.string.swapToZec_info2,
                                fontWeight = FontWeight.Bold,
                                quote.originAsset.tokenTicker,
                                quote.originAsset.chainName
                            )
                        ),
                    primaryButton =
                        ButtonState(
                            text = stringRes(R.string.swapToZec_sentTheFunds),
                            style = if (fundingEnabled) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY,
                            hapticFeedbackType = HapticFeedbackType.Confirm,
                            onClick = ::onSentFundsClick
                        ),
                )
            }.catch { error ->
                if (error is CancellationException) throw error
                emit(null)
                _dialogState.value = trackingFailure
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, kotlin.time.Duration.ZERO),
                initialValue = null
            )

    private fun canFund(displayed: SwapQuoteData.Success): Boolean =
        owns(displayed) && displayed.canFund()

    private fun copyFundingValue(displayed: SwapQuoteData.Success, value: String) {
        if (canFund(displayed)) copyToClipboard(value)
    }

    private fun onBack() {
        if (!owns(publication.value)) return
        if (_dialogState.value != null) {
            _dialogState.value = null
        } else {
            _dialogState.value =
                ErrorState(
                    title = stringRes(R.string.depositFunds_alert_title),
                    message = stringRes(R.string.depositFunds_alert_message),
                    positive =
                        ButtonState(
                            text = stringRes(R.string.swapToZec_sentTheFunds),
                            onClick = ::onSentFundsClick
                        ),
                    negative =
                        ButtonState(
                            text = stringRes(R.string.swapAndPay_cancelSwap),
                            onClick = ::onCancelSwapClick
                        ),
                    onBack = { _dialogState.value = null }
                )
        }
    }

    private fun onCancelSwapClick() {
        _dialogState.value = null
        expected?.let { cancelSwapQuote.cancelIncoming(it) }
    }

    private fun onSentFundsClick() {
        if (!owns(publication.value)) return
        _dialogState.value = null
        expected?.let { saveORSwap(it) }
    }

    private fun onInfoClick() {
        if (owns(publication.value)) navigationRouter.forward(DepositSwapInfoArgs)
    }

    private fun onShareClick(
        displayed: SwapQuoteData.Success,
        isCurrent: () -> Boolean,
    ) = viewModelScope.launch {
        val canShare = { isCurrent() && canFund(displayed) }
        if (!canShare()) return@launch
        val quote = displayed.quote
        shareQR(
            qrData = quote.depositAddress.address,
            shareText =
                stringRes(
                    R.string.swap_to_zec_share_text,
                    stringResByNumber(quote.amountInFormatted),
                    quote.originAsset.tokenTicker.uppercase(),
                    quote.originAsset.chainName,
                    CURRENCY_TICKER
                ),
            sharePickerText = stringRes(R.string.swap_deposit_chooser_title),
            filenamePrefix = "swap_deposit_address_",
            isAllowed = canShare,
        )
    }
}

private const val FUNDING_CLOCK_INTERVAL_MILLIS = 1_000L
