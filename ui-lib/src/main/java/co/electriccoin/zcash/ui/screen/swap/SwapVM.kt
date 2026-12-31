package co.electriccoin.zcash.ui.screen.swap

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
import co.electriccoin.zcash.ui.common.model.SwapDirection
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceArgs
import co.electriccoin.zcash.ui.common.model.SwapDirection.SWAP_FROM_ZEC
import co.electriccoin.zcash.ui.common.model.SwapDirection.SWAP_INTO_ZEC
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.canSpend
import co.electriccoin.zcash.ui.common.model.toSwapMode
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
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapInfoUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapQuoteIfAvailableUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapRefundWarningUseCase
import co.electriccoin.zcash.ui.common.usecase.afterRefundWarning
import co.electriccoin.zcash.ui.common.usecase.RequestSwapQuoteUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.InnerTextFieldState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.TextSelection
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.swap.info.SwapRefundAddressInfoArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.time.Duration.Companion.milliseconds

private const val ZEC_DECIMALS = 8

@Suppress("TooManyFunctions")
internal class SwapVM(
    private val getCuratedSwapAssetsUseCase: GetCuratedSwapAssetsUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val getPreselectedSwapAsset: GetPreselectedSwapAssetUseCase,
    private val swapRepository: SwapRepository,
    private val navigateToSwapInfo: NavigateToSwapInfoUseCase,
    private val cancelSwap: CancelSwapUseCase,
    private val navigationRouter: NavigationRouter,
    private val requestSwapQuote: RequestSwapQuoteUseCase,
    private val navigateToSwapQuoteIfAvailable: NavigateToSwapQuoteIfAvailableUseCase,
    private val swapVMMapper: SwapVMMapper,
    private val navigateToScanAddress: NavigateToScanGenericAddressUseCase,
    private val navigateToSelectSwapRecipient: NavigateToSelectABSwapRecipientUseCase,
    private val navigateToSlippage: NavigateToSlippageUseCase,
    private val navigateToSwapAssetPicker: NavigateToSwapAssetPickerUseCase,
    private val navigateToSwapRefundWarning: NavigateToSwapRefundWarningUseCase,
) : ViewModel() {
    // VM-owned state. The externally-observed `swapAssets`/`account` fields are injected by the
    // `state` combine below, so the VM only ever updates the fields it owns.
    private val internalState =
        MutableStateFlow(
            InternalStateImpl(
                account = null,
                swapAsset = null,
                currencyType = CurrencyType.TOKEN,
                amountTextState = NumberTextFieldInnerState(),
                addressText = "",
                slippage = DEFAULT_SLIPPAGE,
                swapAssets = SwapAssetsData(),
                isRequestingQuote = false,
                selectedContact = null,
                swapDirection = SWAP_INTO_ZEC,
                isEphemeralAddressLocked = false
            )
        )

    private val isCancelStateVisible = MutableStateFlow(false)
    private var quoteActionInProgress = false

    /**
     * Whether the selected account holds spend authority, null until it has loaded; tracked so the
     * direction toggle and the quote request can refuse the swap-from-ZEC direction for an account
     * without it.
     */
    private val isSelectedAccountSpendable = MutableStateFlow<Boolean?>(null)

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
                                text = stringRes(R.string.swapAndPay_cancelPayment),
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

    val state =
        combine(
            internalState,
            getCuratedSwapAssetsUseCase.observe(),
            getSelectedWalletAccount.observe(),
        ) { state, swapAssets, account ->
            createState(
                state.forDirection(state.swapDirection.coerceFor(account?.isSpendable))
                    .copy(swapAssets = swapAssets, account = account)
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private val preselection: SwapPreselection

    init {
        viewModelScope.launch {
            getSelectedWalletAccount
                .observe()
                .map { it?.isSpendable }
                .distinctUntilChanged()
                .collect { isSpendable ->
                    isSelectedAccountSpendable.update { isSpendable }
                    internalState.update { it.forDirection(it.swapDirection.coerceFor(isSpendable)) }
                }
        }
        preselection = SwapPreselection(viewModelScope, getPreselectedSwapAsset, swapRepository) { asset ->
            internalState.update { if (it.swapAsset == null) it.copy(swapAsset = asset) else it }
        }
        viewModelScope.launch {
            swapRepository.assets.collect { assets ->
                val catalog = assets.data ?: return@collect
                internalState.update { state ->
                    val selected = state.swapAsset ?: return@update state
                    val refreshed = catalog.resolveSelection(selected)
                    when {
                        refreshed == selected -> state
                        refreshed != null -> state.copy(swapAsset = refreshed)
                        !assets.isLoading -> state.copy(swapAsset = null)
                        else -> state
                    }
                }
            }
        }
    }

    private val callbacks =
        SwapStateCallbacks(
            onBack = ::onBack,
            onSwapInfoClick = ::onSwapInfoClick,
            onSwapAssetPickerClick = ::onSwapAssetPickerClick,
            onSwapCurrencyTypeClick = ::onSwapCurrencyTypeClick,
            onSlippageClick = ::onSlippageClick,
            onRequestSwapQuoteClick = { amount, fiatAmount, address ->
                onRequestSwapQuoteClick(amount, fiatAmount, address, getSelectedWalletAccount.currentOrNull())
            },
            onTryAgainClick = ::onTryAgainClick,
            onAddressChange = ::onAddressChange,
            onTextFieldChange = ::onTextFieldChange,
            onQrCodeScannerClick = ::onQrCodeScannerClick,
            onAddressBookClick = ::onAddressBookClick,
            onDeleteSelectedContactClick = ::onDeleteSelectedContactClick,
            onBalanceButtonClick = ::onBalanceButtonClick,
            onChangeButtonClick = ::onChangeButtonClick,
            onAddressClick = ::onAddressClick
        )

    private fun createState(rendered: InternalStateImpl): SwapState {
        fun currentDraft(): Boolean {
            val current = internalState.value
            return rendered.account != null &&
                rendered.account == getSelectedWalletAccount.currentOrNull() &&
                swapRepository.assets.value.matchesDraft(rendered.swapAssets, rendered.swapAsset) &&
                current == rendered.copy(account = current.account, swapAssets = current.swapAssets)
        }
        fun edit(action: () -> Unit) {
            val current = internalState.value
            if (current.directionVersion == rendered.directionVersion && !current.isRequestingQuote) action()
        }
        val form = swapVMMapper.createState(
            internalState = rendered,
            callbacks = callbacks.copy(
                onChangeButtonClick = { edit { onChangeButtonClick() } },
                onAddressChange = { edit { onAddressChange(it) } },
                onTextFieldChange = { edit { onTextFieldChange(it) } },
                onDeleteSelectedContactClick = { edit { onDeleteSelectedContactClick() } },
                onAddressBookClick = { edit { onAddressBookClick() } },
                onQrCodeScannerClick = { edit { onQrCodeScannerClick() } },
                onSwapCurrencyTypeClick = { amount ->
                    if (currentDraft()) onSwapCurrencyTypeClick(amount)
                },
                onRequestSwapQuoteClick = { amount, fiatAmount, address ->
                    if (currentDraft()) onRequestSwapQuoteClick(amount, fiatAmount, address, rendered.account)
                }
            )
        )
        return if (rendered.quoteChanged && form.infoFooter == null) {
            form.copy(infoFooter = stringRes(R.string.private_quote_changed))
        } else {
            form
        }
    }

    private fun onBalanceButtonClick() {
        val current = internalState.value
        if (current.isRequestingQuote || quoteActionInProgress) return
        if (isSelectedAccountSpendable.value == true && current.swapDirection == SWAP_FROM_ZEC &&
            state.value?.amountTextField?.max?.isLoading == false
        ) {
            navigationRouter.forward(SpendableBalanceArgs)
        }
    }

    private fun onChangeButtonClick() {
        if (isSelectedAccountSpendable.value != true) return
        internalState.update {
            if (it.isRequestingQuote) it
            else it.forDirection(if (it.swapDirection == SWAP_FROM_ZEC) SWAP_INTO_ZEC else SWAP_FROM_ZEC)
        }
    }

    private fun onAddressClick() {
        val asset = internalState.value.swapAsset
        navigationRouter.forward(
            SwapRefundAddressInfoArgs(tokenTicker = asset?.tokenTicker, chainTicker = asset?.chainTicker)
        )
    }

    private fun onDeleteSelectedContactClick() =
        internalState.update { it.copy(selectedContact = null, quoteChanged = false) }

    private fun onTryAgainClick() = swapRepository.requestRefreshAssets()

    private fun onAddressBookClick() =
        viewModelScope.launch {
            val opened = internalState.value
            val network = opened.swapAsset?.chainTicker
            val selected = preselection.pick<EnhancedABContact>({ it.blockchain != null }) {
                navigateToSelectSwapRecipient(network = network)
            } ?: return@launch
            val chain = selected.blockchain?.chainTicker
            val matching = if (network == null && chain != null) {
                getCuratedSwapAssetsUseCase().data?.singleOrNull { it.chainTicker.equals(chain, ignoreCase = true) }
            } else {
                null
            }
            internalState.update {
                if (it.directionVersion != opened.directionVersion) return@update it
                it.copy(
                    selectedContact = selected,
                    addressText = "",
                    swapAsset = it.swapAsset ?: matching,
                    quoteChanged = false,
                )
            }
        }

    private fun onQrCodeScannerClick() =
        viewModelScope.launch {
            val version = internalState.value.directionVersion
            val result = navigateToScanAddress()
            if (result != null && internalState.value.directionVersion == version) {
                onAddressChange(result.rawInput ?: result.address)
            }
        }

    private fun onSlippageClick(fiatAmount: BigDecimal?) =
        viewModelScope.launch {
            val newSlippage =
                navigateToSlippage(
                    currentSlippage = internalState.value.slippage,
                    fiatAmount = fiatAmount,
                    mode = internalState.value.swapDirection.toSwapMode()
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

    private fun onSwapCurrencyTypeClick(newTextFieldAmount: BigDecimal?) {
        internalState.update {
            val isTokenInput = it.currencyType == CurrencyType.FIAT
            val decimals = if (it.swapDirection == SWAP_FROM_ZEC) ZEC_DECIMALS else it.swapAsset?.decimals
            val amount =
                if (isTokenInput && decimals != null) {
                    newTextFieldAmount?.setScale(decimals, RoundingMode.DOWN)?.stripTrailingZeros()
                } else {
                    newTextFieldAmount
                }
            val value =
                amount?.let { number ->
                    if (isTokenInput) {
                        stringResByNumber(number, minDecimals = 0, includeGroupingSeparator = false)
                    } else {
                        stringResByDynamicNumber(number, includeGroupingSeparator = false)
                    }
                } ?: stringRes("")
            it.copy(
                amountTextState =
                    NumberTextFieldInnerState(
                        innerTextFieldState = InnerTextFieldState(value = value, selection = TextSelection.End),
                        amount = amount,
                        lastValidAmount = amount
                    ),
                quoteChanged = false,
                currencyType = if (isTokenInput) CurrencyType.TOKEN else CurrencyType.FIAT
            )
        }
    }

    private fun onTextFieldChange(new: NumberTextFieldInnerState) =
        internalState.update {
            it.copy(amountTextState = new, quoteChanged = it.quoteChanged && it.amountTextState.amount == new.amount)
        }

    private fun InternalState.matchesDestination(address: String, asset: SwapAsset): Boolean =
        (selectedContact?.address ?: addressText) == address &&
            validateSwapRecipient(
                address, asset.chainTicker, asset.tokenTicker, selectedContact?.blockchain?.chainTicker,
                allowPaymentAmount = false
            ).isValid

    /** Gates the quote request behind the refund warning, on the direction snapshotted at tap time. */
    private fun onRequestSwapQuoteClick(
        amount: BigDecimal,
        fiatAmount: BigDecimal?,
        address: String,
        account: WalletAccount?,
    ) = viewModelScope.launch {
        if (account == null) return@launch
        val snapshot = internalState.value
        if (snapshot.isRequestingQuote || quoteActionInProgress) return@launch
        val asset = snapshot.swapAsset ?: return@launch
        val slippage = snapshot.slippage
        val direction = snapshot.swapDirection
        if (direction != direction.coerceFor(account.isSpendable)) return@launch
        val origin = if (direction == SWAP_FROM_ZEC) swapRepository.assets.value.zecAsset else asset
        if (origin == null || !amount.fitsAsset(origin)) return@launch
        if (!snapshot.matchesDestination(address, asset)) return@launch
        val contactNetwork = snapshot.selectedContact?.blockchain?.chainTicker
        quoteActionInProgress = true
        try {
            requestSwapQuote.afterRefundWarning(
                expected = account,
                router = navigationRouter,
                confirm = { navigateToSwapRefundWarning(fiatAmount, direction.toSwapMode()) }
            ) {
                if (!snapshot.stillMatchesQuote(amount, asset, direction)) {
                    internalState.update { it.copy(quoteChanged = true) }
                    return@afterRefundWarning
                }
                internalState.update { it.copy(isRequestingQuote = true, quoteChanged = false) }
                when (direction) {
                    SWAP_FROM_ZEC -> {
                        requestSwapQuote.requestExactInput(
                            amount = amount,
                            address = address,
                            selectedAsset = asset,
                            slippage = slippage,
                            canNavigateToSwapQuote = { !isCancelStateVisible.value },
                            contactNetwork = contactNetwork
                        )
                    }

                    SWAP_INTO_ZEC -> {
                        requestSwapQuote.requestFlexInputIntoZec(
                            amount = amount,
                            refundAddress = address,
                            selectedAsset = asset,
                            slippage = slippage,
                            canNavigateToSwapQuote = { !isCancelStateVisible.value },
                            contactNetwork = contactNetwork
                        )
                    }
                }
            }
        } finally {
            quoteActionInProgress = false
            internalState.update { it.copy(isRequestingQuote = false) }
        }
    }

    // A refund warning can outlive the rate used to convert a fiat entry.
    private fun InternalStateImpl.stillMatchesQuote(
        amount: BigDecimal,
        selected: SwapAsset,
        direction: SwapDirection,
    ): Boolean {
        val current = internalState.value
        val catalog = swapRepository.assets.value
        val latest = catalog.data?.resolveSelection(selected)
        if (latest == null || current.swapAsset?.assetId != selected.assetId ||
            current.copy(swapAsset = selected) != this
        ) return false
        val origin = if (direction == SWAP_FROM_ZEC) catalog.zecAsset else latest
        return currencyType == CurrencyType.TOKEN ||
            origin?.tokensForFiat(amountTextState.amount)?.compareTo(amount) == 0
    }

    private fun onSwapInfoClick() = navigateToSwapInfo()

    private fun onAddressChange(new: String) =
        internalState.update { it.copy(selectedContact = null, addressText = new, quoteChanged = false) }

    private fun onSwapAssetPickerClick() =
        viewModelScope.launch {
            if (internalState.value.isRequestingQuote || quoteActionInProgress) return@launch
            val picked = preselection.pick { navigateToSwapAssetPicker() } ?: return@launch
            internalState.update { state ->
                val current = swapRepository.assets.value.data?.resolveSelection(picked)
                if (state.isRequestingQuote || current == null || current == state.swapAsset) state
                else state.copy(swapAsset = current, quoteChanged = false)
            }
        }
}

/**
 * A view-only account holds no spend authority ([isSpendable] false), so it may only swap into ZEC;
 * any other direction is reset to [SWAP_INTO_ZEC]. An account that has not loaded yet (null) keeps
 * the current direction.
 */
private fun SwapDirection.coerceFor(isSpendable: Boolean?): SwapDirection =
    if (isSpendable == false) SWAP_INTO_ZEC else this

internal enum class CurrencyType { TOKEN, FIAT }

internal interface InternalState {
    val account: WalletAccount?
    val swapAsset: SwapAsset?
    val currencyType: CurrencyType
    val amountTextState: NumberTextFieldInnerState
    val addressText: String
    val slippage: BigDecimal
    val swapAssets: SwapAssetsData
    val isRequestingQuote: Boolean
    val selectedContact: EnhancedABContact?
    val swapDirection: SwapDirection
    val isEphemeralAddressLocked: Boolean

    /**
     * Delegates to the shared [co.electriccoin.zcash.ui.common.model.canSpend] primitive — the same
     * one the pre-quote check in
     * [co.electriccoin.zcash.ui.common.usecase.RequestSwapQuoteUseCase.requestExactInput] validates
     * against. Re-evaluated whenever the selected account emits a new balance. Null while the
     * balance has not loaded yet.
     */
    fun canSpend(amount: Zatoshi): Boolean? = account.canSpend(amount)
}

internal data class InternalStateImpl(
    override val account: WalletAccount?,
    override val swapAsset: SwapAsset?,
    override val currencyType: CurrencyType,
    override val amountTextState: NumberTextFieldInnerState,
    override val addressText: String,
    override val slippage: BigDecimal,
    override val swapAssets: SwapAssetsData,
    override val isRequestingQuote: Boolean,
    override val selectedContact: EnhancedABContact?,
    override val swapDirection: SwapDirection,
    override val isEphemeralAddressLocked: Boolean,
    val quoteChanged: Boolean = false,
    val directionVersion: Long = 0,
) : InternalState {
    // A refund address is not a payment recipient. Token amounts also change units on reversal.
    fun forDirection(direction: SwapDirection): InternalStateImpl =
        if (direction == swapDirection) this else copy(
            swapDirection = direction,
            directionVersion = directionVersion + 1,
            addressText = "",
            selectedContact = null,
            amountTextState = if (currencyType == CurrencyType.TOKEN) NumberTextFieldInnerState() else amountTextState,
            quoteChanged = false,
        )
}
