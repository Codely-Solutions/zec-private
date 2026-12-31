package co.electriccoin.zcash.ui.screen.pay

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.fitsAsset
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.resolveSelection
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.canSpend
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.GetCuratedSwapAssetsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetPreselectedSwapAssetUseCase
import co.electriccoin.zcash.ui.common.usecase.SwapPreselection
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectABSwapRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSlippageUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapAssetPickerUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapQuoteIfAvailableUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapRefundWarningUseCase
import co.electriccoin.zcash.ui.common.usecase.afterRefundWarning
import co.electriccoin.zcash.ui.common.usecase.RequestSwapQuoteUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.pay.info.PayInfoArgs
import co.electriccoin.zcash.ui.screen.swap.SwapCancelState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import kotlin.time.Duration.Companion.milliseconds

@Suppress("TooManyFunctions")
internal class PayVM(
    getCuratedSwapAssetsUseCase: GetCuratedSwapAssetsUseCase,
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val swapRepository: SwapRepository,
    private val cancelSwap: CancelSwapUseCase,
    private val navigationRouter: NavigationRouter,
    private val requestSwapQuote: RequestSwapQuoteUseCase,
    private val navigateToSwapQuoteIfAvailable: NavigateToSwapQuoteIfAvailableUseCase,
    private val exactOutputVMMapper: ExactOutputVMMapper,
    private val navigateToScanAddress: NavigateToScanGenericAddressUseCase,
    private val navigateToSelectSwapRecipient: NavigateToSelectABSwapRecipientUseCase,
    private val getPreselectedSwapAsset: GetPreselectedSwapAssetUseCase,
    private val navigateToSlippage: NavigateToSlippageUseCase,
    private val navigateToSwapAssetPicker: NavigateToSwapAssetPickerUseCase,
    private val navigateToSwapRefundWarning: NavigateToSwapRefundWarningUseCase,
) : ViewModel() {
    // VM-owned state. The externally-observed `swapAssets`/`account` fields are
    // injected by the `state` combine below, so the VM only ever updates the fields it owns.
    private val internalState =
        MutableStateFlow(
            InternalStateImpl(
                address = "",
                selectedABContact = null,
                asset = null,
                amount = NumberTextFieldInnerState(),
                fiatAmount = NumberTextFieldInnerState(),
                slippage = DEFAULT_SLIPPAGE,
                isRequestingQuote = false,
                account = null,
                swapAssets = SwapAssetsData(),
                isEphemeralAddressLocked = false
            )
        )

    private val isCancelStateVisible = MutableStateFlow(false)
    private var quoteActionInProgress = false

    val cancelState =
        isCancelStateVisible
            .map { isVisible ->
                if (isVisible) {
                    SwapCancelState(
                        icon = imageRes(R.drawable.ic_swap_quote_cancel),
                        title = stringRes(R.string.swapAndPay_canceltitle),
                        subtitle = stringRes(R.string.swapAndPay_cancelMsg),
                        negativeButton =
                            ButtonState(
                                text = stringRes(R.string.swapAndPay_cancelSwap),
                                onClick = ::onCancelSwapClick
                            ),
                        positiveButton =
                            ButtonState(
                                text = stringRes(R.string.swap_cancel_positive),
                                onClick = ::onDismissCancelClick
                            ),
                        onBack = ::onBack
                    )
                } else {
                    null
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    // Stable handlers; quote dispatch adds a guard for the state used by each rendered button.
    private val callbacks =
        ExactOutputStateCallbacks(
            onBack = ::onBack,
            onSwapInfoClick = ::onInfoClick,
            onSwapAssetPickerClick = ::onSwapAssetPickerClick,
            onSlippageClick = ::onSlippageClick,
            onRequestSwapQuoteClick = { amount, fiatAmount, address ->
                onRequestSwapQuoteClick(amount, fiatAmount, address, getSelectedWalletAccount.currentOrNull())
            },
            onTryAgainClick = ::onTryAgainClick,
            onAddressChange = ::onAddressChange,
            onTextFieldChange = ::onTextFieldChange,
            onQrCodeScannerClick = ::onQrCodeScannerClick,
            onAddressBookClick = ::onAddressBookClick,
            onDeleteSelectedContactClick = ::onDeleteSelectedContactClick
        )

    val state =
        combine(
            internalState,
            getCuratedSwapAssetsUseCase.observe(),
            getSelectedWalletAccount.observe(),
        ) { state, swapAssets, account ->
            val form = exactOutputVMMapper.createState(
                internalState =
                    state.copy(
                        swapAssets = swapAssets,
                        account = account
                    ),
                callbacks = callbacks.copy(
                    onTextFieldChange = { amount, fiat, editingFiat ->
                        applyFormEdit(state, amount, fiat, editingFiat)
                    },
                    onRequestSwapQuoteClick = { amount, fiatAmount, address ->
                        if (internalState.value == state && account != null &&
                            swapRepository.assets.value.matchesDraft(swapAssets, state.asset)
                        ) {
                            onRequestSwapQuoteClick(amount, fiatAmount, address, account)
                        }
                    }
                )
            )
            if (state.quoteChanged && form.infoFooter == null) {
                form.copy(infoFooter = stringRes(R.string.private_quote_changed))
            } else {
                form
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private val preselection: SwapPreselection

    init {
        preselection = SwapPreselection(viewModelScope, getPreselectedSwapAsset, swapRepository) { asset ->
            internalState.update { if (it.asset == null) it.withAsset(asset) else it }
        }
        viewModelScope.launch {
            swapRepository.assets.collect { assets ->
                val catalog = assets.data ?: return@collect
                internalState.update { state ->
                    val selected = state.asset ?: return@update state
                    val refreshed = catalog.resolveSelection(selected)
                    when {
                        refreshed != null -> state.selectAsset(refreshed)
                        !assets.isLoading -> state.withAsset(null)
                        else -> state
                    }
                }
            }
        }
    }

    private fun onDeleteSelectedContactClick() =
        internalState.update { it.copy(selectedABContact = null, quoteChanged = false) }

    private fun onTryAgainClick() = swapRepository.requestRefreshAssets()

    private fun onAddressBookClick() =
        viewModelScope.launch {
            val network = internalState.value.asset?.chainTicker
            val selected = preselection.pick<EnhancedABContact>({ it.blockchain != null }) {
                navigateToSelectSwapRecipient(network = network)
            } ?: return@launch
            internalState.update { it.forNewRecipient().copy(selectedABContact = selected, address = "") }
        }

    private fun onQrCodeScannerClick() =
        viewModelScope.launch {
            val result = navigateToScanAddress()
            if (result != null) {
                onAddressChange(result.rawInput ?: result.address)
            }
        }

    private fun onSlippageClick(fiatAmount: BigDecimal?) =
        viewModelScope.launch {
            val newSlippage =
                navigateToSlippage(
                    currentSlippage = internalState.value.slippage,
                    fiatAmount = fiatAmount,
                    mode = SwapMode.EXACT_OUTPUT
                )
            if (newSlippage != null) {
                internalState.update { it.copy(slippage = newSlippage, quoteChanged = false) }
            }
        }

    private fun onBack() =
        viewModelScope.launch {
            if (internalState.value.isRequestingQuote) {
                isCancelStateVisible.update { true }
            } else if (isCancelStateVisible.value) {
                isCancelStateVisible.update { false }
                navigateToSwapQuoteIfAvailable { hideCancelBottomSheet() }
            } else {
                if (isCancelStateVisible.value) {
                    hideCancelBottomSheet()
                }
                cancelSwap()
            }
        }

    private fun onCancelSwapClick() =
        viewModelScope.launch {
            if (isCancelStateVisible.value) {
                hideCancelBottomSheet()
            }
            cancelSwap()
        }

    private fun onDismissCancelClick() =
        viewModelScope.launch {
            isCancelStateVisible.update { false }
            navigateToSwapQuoteIfAvailable { hideCancelBottomSheet() }
        }

    @Suppress("MagicNumber")
    private suspend fun hideCancelBottomSheet() {
        isCancelStateVisible.update { false }
        delay(350.milliseconds)
    }

    // A price refresh can land between a field event and its delivery to the wallet.
    private fun applyFormEdit(
        rendered: InternalStateImpl,
        amount: NumberTextFieldInnerState,
        fiat: NumberTextFieldInnerState,
        editingFiat: Boolean,
    ) {
        val current = internalState.value
        if (current.address != rendered.address || current.selectedABContact != rendered.selectedABContact) return
        val event = if (editingFiat) fiat else amount
        val shown = rendered.inputField(editingFiat)
        val live = current.inputField(editingFiat)
        if (event.sameInputAs(shown) && !shown.sameInputAs(live)) return
        if (current.asset == rendered.asset) {
            onTextFieldChange(amount, fiat, editingFiat)
        } else if (rendered.asset == null || current.asset == null || rendered.asset.assetId == current.asset.assetId) {
            if (editingFiat && !fiat.sameInputAs(rendered.fiatAmount)) {
                val quantity = exactOutputVMMapper.createAmountInnerState(fiat, current.amount, current.asset)
                onTextFieldChange(quantity, fiat, true)
            } else if (!editingFiat && !amount.sameInputAs(rendered.amount)) {
                val estimate = exactOutputVMMapper.createFiatAmountInnerState(amount, current.fiatAmount, current.asset)
                onTextFieldChange(amount, estimate, false)
            }
        }
    }

    private fun onTextFieldChange(
        amount: NumberTextFieldInnerState,
        fiat: NumberTextFieldInnerState,
        editingFiat: Boolean,
    ) {
        internalState.update {
            val edited = if (editingFiat) !fiat.sameInputAs(it.fiatAmount) else !amount.sameInputAs(it.amount)
            it.copy(
                amount = if (editingFiat && !edited) it.amount else amount,
                fiatAmount = if (!editingFiat && !edited) it.fiatAmount else fiat,
                quoteChanged = it.quoteChanged && !edited,
                requestAmount = if (edited) RequestAmount.EDITED else it.requestAmount,
                enteredFiat = if (edited) editingFiat else it.enteredFiat,
            )
        }
    }

    /** Gates the quote request behind the refund warning before the CTA starts spinning. */
    private fun onRequestSwapQuoteClick(
        amount: BigDecimal,
        fiatAmount: BigDecimal?,
        address: String,
        account: WalletAccount?,
    ) = viewModelScope.launch {
        if (account == null) return@launch
        val snapshot = internalState.value
        if (snapshot.isRequestingQuote || quoteActionInProgress) return@launch
        val asset = snapshot.asset ?: return@launch
        if (!amount.fitsAsset(asset)) return@launch
        val slippage = snapshot.slippage
        val contactNetwork = snapshot.selectedABContact?.blockchain?.chainTicker
        val currentAddress = snapshot.selectedABContact?.address ?: snapshot.address
        if (currentAddress != address || !validateSwapRecipient(
                address, asset.chainTicker, asset.tokenTicker, contactNetwork
            ).isValid
        ) return@launch
        quoteActionInProgress = true
        try {
            requestSwapQuote.afterRefundWarning(
                expected = account,
                router = navigationRouter,
                confirm = { navigateToSwapRefundWarning(fiatAmount, SwapMode.EXACT_OUTPUT) }
            ) {
                if (!snapshot.stillMatchesQuote(asset)) {
                    internalState.update { it.copy(quoteChanged = true) }
                    return@afterRefundWarning
                }
                internalState.update { it.copy(isRequestingQuote = true, quoteChanged = false) }
                requestSwapQuote.requestExactOutput(
                    amount = amount,
                    address = address,
                    selectedAsset = asset,
                    slippage = slippage,
                    canNavigateToSwapQuote = { !isCancelStateVisible.value },
                    contactNetwork = contactNetwork
                )
            }
        } finally {
            quoteActionInProgress = false
            internalState.update { it.copy(isRequestingQuote = false) }
        }
    }

    private fun onInfoClick() = navigationRouter.forward(PayInfoArgs)

    // A pending field edit can arrive while navigation returns from the refund warning.
    private fun InternalStateImpl.stillMatchesQuote(selected: SwapAsset): Boolean {
        val current = internalState.value
        val latest = swapRepository.assets.value.data?.resolveSelection(selected) ?: return false
        val sameRecipient = current.address == address && current.selectedABContact == selectedABContact
        val sameAmount = current.amount.amount == amount.amount && current.enteredFiat == enteredFiat &&
            (!enteredFiat || current.fiatAmount.amount == fiatAmount.amount)
        return current.asset == latest && current.slippage == slippage && sameRecipient && sameAmount
    }

    private fun onAddressChange(new: String) =
        internalState.update { state ->
            val recipient = validateSwapRecipient(new, state.asset?.chainTicker, state.asset?.tokenTicker)
            val base = if (new == state.address) state else state.forNewRecipient()
            val edited = base.copy(selectedABContact = null, address = new)
            val requestedAmount = recipient.input?.amount.takeIf {
                recipient.isValid && edited.requestAmount != RequestAmount.EDITED
            }
            if (requestedAmount == null) edited else edited.copy(
                requestAmount = RequestAmount.PREFILLED,
                enteredFiat = false,
                amount = NumberTextFieldInnerState.fromAmount(requestedAmount),
                fiatAmount = NumberTextFieldInnerState()
            ).withAsset(state.asset)
        }

    private fun onSwapAssetPickerClick() =
        viewModelScope.launch {
            if (internalState.value.isRequestingQuote || quoteActionInProgress) return@launch
            val picked = preselection.pick { navigateToSwapAssetPicker() } ?: return@launch
            internalState.update { state ->
                val current = swapRepository.assets.value.data?.resolveSelection(picked)
                if (state.isRequestingQuote || current == null) state
                else state.selectAsset(current).copy(quoteChanged = false)
            }
        }

    // A picker result can see a new price before the repository collector runs.
    private fun InternalStateImpl.selectAsset(next: SwapAsset): InternalStateImpl =
        when {
            next == asset -> this
            asset != null && asset.assetId == next.assetId && asset.usdPrice == next.usdPrice -> copy(asset = next)
            else -> withAsset(next)
        }

    private fun InternalStateImpl.withAsset(asset: SwapAsset?): InternalStateImpl {
        val recipient =
            if (requestAmount != RequestAmount.EDITED && asset?.assetId != this.asset?.assetId) {
                validateSwapRecipient(
                    selectedABContact?.address ?: address,
                    asset?.chainTicker,
                    asset?.tokenTicker,
                    selectedABContact?.blockchain?.chainTicker
                )
            } else {
                null
            }
        val requestedAmount = recipient?.input?.amount.takeIf { recipient?.isValid == true }
        val amountState = requestedAmount?.let { NumberTextFieldInnerState.fromAmount(it) } ?: amount
        return when {
            requestedAmount == null && requestAmount == RequestAmount.PREFILLED &&
                asset?.assetId != this.asset?.assetId -> forNewRecipient().copy(asset = asset)

            requestedAmount == null && enteredFiat -> {
                val converted = if (asset?.usdPrice?.signum() == 1) {
                    exactOutputVMMapper.createAmountInnerState(fiatAmount, amountState, asset)
                } else {
                    NumberTextFieldInnerState()
                }
                copy(asset = asset, amount = converted)
            }

            else -> copy(
                asset = asset,
                enteredFiat = false,
                requestAmount = if (requestedAmount != null) RequestAmount.PREFILLED else requestAmount,
                amount = amountState,
                fiatAmount = exactOutputVMMapper.createFiatAmountInnerState(amountState, fiatAmount, asset)
            )
        }
    }
}

internal interface InternalState {
    val address: String
    val selectedABContact: EnhancedABContact?
    val asset: SwapAsset?
    val amount: NumberTextFieldInnerState
    val fiatAmount: NumberTextFieldInnerState
    val slippage: BigDecimal
    val isRequestingQuote: Boolean
    val account: WalletAccount?
    val swapAssets: SwapAssetsData
    val isEphemeralAddressLocked: Boolean

    /**
     * Delegates to the shared [co.electriccoin.zcash.ui.common.model.canSpend] primitive.
     * Re-evaluated whenever the selected account emits a new balance. Null while the balance has
     * not loaded yet.
     */
    fun canSpend(amount: Zatoshi): Boolean? = account.canSpend(amount)
}

private fun InternalState.inputField(editingFiat: Boolean) = if (editingFiat) fiatAmount else amount

internal enum class RequestAmount { PENDING, PREFILLED, EDITED }

private fun InternalStateImpl.forNewRecipient(): InternalStateImpl =
    if (requestAmount == RequestAmount.PREFILLED) {
        copy(
            amount = NumberTextFieldInnerState(),
            fiatAmount = NumberTextFieldInnerState(),
            enteredFiat = false,
            quoteChanged = false,
            requestAmount = RequestAmount.PENDING,
        )
    } else {
        copy(requestAmount = RequestAmount.PENDING, quoteChanged = false)
    }

internal data class InternalStateImpl(
    override val address: String,
    override val selectedABContact: EnhancedABContact?,
    override val asset: SwapAsset?,
    override val amount: NumberTextFieldInnerState,
    override val fiatAmount: NumberTextFieldInnerState,
    override val slippage: BigDecimal,
    override val isRequestingQuote: Boolean,
    override val account: WalletAccount?,
    override val swapAssets: SwapAssetsData,
    override val isEphemeralAddressLocked: Boolean,
    val quoteChanged: Boolean = false,
    // A pending URI amount may prefill after asset selection until the user edits either amount field.
    val requestAmount: RequestAmount = RequestAmount.PENDING,
    val enteredFiat: Boolean = false,
) : InternalState
