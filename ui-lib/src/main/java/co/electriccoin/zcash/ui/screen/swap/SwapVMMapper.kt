package co.electriccoin.zcash.ui.screen.swap

import cash.z.ecc.android.sdk.ext.Conversions
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.errorText
import co.electriccoin.zcash.ui.common.model.fitsAsset
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapDirection
import co.electriccoin.zcash.ui.common.model.SwapDirection.SWAP_FROM_ZEC
import co.electriccoin.zcash.ui.common.model.SwapDirection.SWAP_INTO_ZEC
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.design.component.AssetCardState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ChipButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.component.listitem.SimpleListItemState
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.asPrivacySensitive
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByDynamicNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.swap.CurrencyType.FIAT
import co.electriccoin.zcash.ui.screen.swap.CurrencyType.TOKEN
import co.electriccoin.zcash.ui.screen.swap.ui.SwapAmountTextFieldState
import co.electriccoin.zcash.ui.screen.swap.ui.SwapAmountTextState
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.util.isServiceUnavailable
import io.ktor.client.plugins.ResponseException
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.absoluteValue

@Suppress("TooManyFunctions")
internal class SwapVMMapper {
    fun createState(
        internalState: InternalState,
        callbacks: SwapStateCallbacks,
    ): SwapState {
        val state = SwapInternalState(internalState)
        val textFieldState =
            createAmountTextFieldState(
                state = state,
                onSwapCurrencyTypeClick = callbacks.onSwapCurrencyTypeClick,
                onTextFieldChange = callbacks.onTextFieldChange,
                onBalanceButtonClick = callbacks.onBalanceButtonClick,
                onSwapAssetPickerClick = callbacks.onSwapAssetPickerClick
            )
        return SwapState(
            amountTextField = textFieldState,
            slippage =
                createSlippageState(
                    state = state,
                    onSlippageClick = callbacks.onSlippageClick
                ),
            amountText =
                createAmountTextState(
                    state = state,
                    onSwapAssetPickerClick = callbacks.onSwapAssetPickerClick
                ),
            addressContact =
                createAddressContactState(
                    state = state,
                    onDeleteSelectedContactClick = callbacks.onDeleteSelectedContactClick
                ),
            address =
                createAddressState(
                    state = state,
                    onAddressChange = callbacks.onAddressChange
                ),
            onBack = callbacks.onBack,
            swapInfoButton =
                IconButtonState(
                    co.electriccoin.zcash.ui.design.R.drawable.ic_info,
                    contentDescription = stringRes(R.string.swap_help_action),
                    onClick = callbacks.onSwapInfoClick
                ),
            infoItems = createListItems(state),
            qrScannerButton =
                IconButtonState(
                    icon = R.drawable.qr_code_icon,
                    contentDescription = stringRes(R.string.send_scan_content_description),
                    onClick = callbacks.onQrCodeScannerClick,
                    isEnabled = !state.isRequestingQuote
                ),
            addressBookButton =
                IconButtonState(
                    icon = R.drawable.send_address_book,
                    contentDescription = stringRes(R.string.send_address_book_content_description),
                    onClick = callbacks.onAddressBookClick,
                    isEnabled = !state.isRequestingQuote
                ),
            errorFooter = createErrorFooterState(state),
            primaryButton =
                createPrimaryButtonState(
                    textField = textFieldState,
                    state = state,
                    onRequestSwapQuoteClick = callbacks.onRequestSwapQuoteClick,
                    onTryAgainClick = callbacks.onTryAgainClick
                ),
            addressLocation =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> SwapState.AddressLocation.BOTTOM
                    SWAP_INTO_ZEC -> SwapState.AddressLocation.TOP
                },
            infoFooter = null,
            changeModeButton =
                IconButtonState(
                    icon = R.drawable.ic_swap_change_mode,
                    contentDescription = stringRes(
                        if (state.swapDirection == SWAP_FROM_ZEC) R.string.swap_receive_zec else R.string.swap_send_zec
                    ),
                    onClick = callbacks.onChangeButtonClick,
                    isEnabled = !state.isRequestingQuote
                ).takeIf { state.account?.isSpendable == true },
            onAddressClick =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> null
                    SWAP_INTO_ZEC -> callbacks.onAddressClick
                },
            addressPlaceholder =
                state.swapAsset
                    ?.let {
                        stringRes(
                            co.electriccoin.zcash.ui.design.R.string.general_enter_address_partial,
                            it.chainName
                        )
                    } ?: stringRes(co.electriccoin.zcash.ui.design.R.string.general_enter_address)
        )
    }

    private fun createAddressContactState(
        state: SwapInternalState,
        onDeleteSelectedContactClick: () -> Unit
    ): ChipButtonState? {
        if (state.selectedContact == null) return null

        return ChipButtonState(
            text = stringRes(state.selectedContact.contact.name),
            onClick = onDeleteSelectedContactClick,
            endIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chip_close,
            isEnabled = !state.isRequestingQuote
        )
    }

    @Suppress("CyclomaticComplexMethod")
    private fun createAmountTextFieldState(
        state: SwapInternalState,
        onSwapCurrencyTypeClick: (BigDecimal?) -> Unit,
        onTextFieldChange: (NumberTextFieldInnerState) -> Unit,
        onBalanceButtonClick: () -> Unit,
        onSwapAssetPickerClick: () -> Unit
    ): SwapAmountTextFieldState {
        val amountFiat = state.getOriginFiatAmount()
        val originAmount = state.getOriginTokenAmount()
        val converted = if (state.currencyType == TOKEN) amountFiat else originAmount
        val positiveInput = state.amountTextState.amount?.signum() == 1
        val unavailable = positiveInput && converted == null
        val precisionError = state.originAsset?.takeIf { originAmount?.fitsAsset(it) == false }?.let {
            stringRes(R.string.private_pay_precision, it.tokenTicker, it.decimals)
        }
        val canSwitch = precisionError == null && !state.isRequestingQuote &&
            (!positiveInput || converted?.signum() == 1)
        return SwapAmountTextFieldState(
            title = stringRes(R.string.swapAndPay_from),
            error = precisionError ?:
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> {
                        if (originAmount != null && state.canSpend(originAmount.convertZecToZatoshi()) == false) {
                            stringRes(R.string.send_error_insufficientFunds)
                        } else {
                            null
                        }
                    }

                    SWAP_INTO_ZEC -> {
                        null
                    }
                },
            token =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> {
                        AssetCardState.Data(
                            token = stringRes(cash.z.ecc.sdk.ext.R.string.zcash_token_zec),
                            bigIcon = imageRes(R.drawable.ic_zec_round_full),
                            onClick = null
                        )
                    }

                    SWAP_INTO_ZEC -> {
                        assetCard(state, onSwapAssetPickerClick)
                    }
                },
            textFieldPrefix =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> {
                        when (state.currencyType) {
                            TOKEN -> imageRes(R.drawable.ic_send_zashi)
                            FIAT -> imageRes(R.drawable.ic_send_usd)
                        }
                    }

                    SWAP_INTO_ZEC -> {
                        when (state.currencyType) {
                            TOKEN -> null
                            FIAT -> imageRes(R.drawable.ic_send_usd)
                        }
                    }
                },
            textField =
                NumberTextFieldState(
                    innerState = state.amountTextState,
                    onValueChange = onTextFieldChange,
                    isEnabled = !state.isRequestingQuote
                ),
            secondaryText =
                if (unavailable) {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.fiat_currency_conversion_rate_unavailable)
                } else when (state.currencyType) {
                    TOKEN -> {
                        stringResByDynamicCurrencyNumber(
                            amount = amountFiat ?: BigDecimal(0),
                            ticker = FiatCurrency.USD.symbol,
                        )
                    }

                    FIAT -> {
                        stringResByDynamicCurrencyNumber(
                            originAmount ?: BigDecimal(0),
                            state.originAsset?.tokenTicker.orEmpty()
                        )
                    }
                },
            max =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> createMaxState(state, onBalanceButtonClick)
                    SWAP_INTO_ZEC -> null
                },
            onSwapChange = {
                if (canSwitch) onSwapCurrencyTypeClick(converted?.takeIf { it.signum() > 0 })
            },
            enterFiat = state.currencyType == TOKEN,
            isSwapChangeEnabled = canSwitch
        )
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun createMaxState(
        state: SwapInternalState,
        onBalanceButtonClick: () -> Unit
    ): ButtonState {
        val loadingState =
            ButtonState(
                text = stringRes(R.string.balance_availableTitle),
                isLoading = true,
                onClick = onBalanceButtonClick
            )

        val b = state.account?.loadedBalances ?: return loadingState

        val amount = when (state.currencyType) {
            TOKEN -> stringRes(b.paymentBalance, TickerLocation.HIDDEN)
            FIAT -> state.getTotalSpendableFiatBalance(b.paymentBalance)?.let {
                stringResByDynamicCurrencyNumber(it, FiatCurrency.USD.symbol)
            } ?: stringRes(b.paymentBalance)
        }
        return ButtonState(
            text = stringRes(R.string.swapAndPay_max, amount.asPrivacySensitive()),
            isEnabled = !state.isRequestingQuote,
            onClick = onBalanceButtonClick
        )
    }

    private fun assetCard(state: SwapInternalState, onClick: (() -> Unit)?): AssetCardState {
        val asset = state.swapAsset ?: return AssetCardState.Loading(
            onClick = onClick,
            isEnabled = !state.isRequestingQuote
        )
        return AssetCardState.Data(
            token = stringRes(asset.tokenTicker),
            chain = asset.chainName,
            bigIcon = asset.tokenIcon,
            smallIcon = asset.chainIcon,
            onClick = onClick,
            isEnabled = !state.isRequestingQuote
        )
    }

    private fun createAmountTextState(
        state: SwapInternalState,
        onSwapAssetPickerClick: (() -> Unit)?
    ): SwapAmountTextState {
        val destination = state.getDestinationAssetAmount()
        val unavailable = destination == null && state.amountTextState.amount?.signum() == 1
        val displayAmount = destination ?: BigDecimal.ZERO
        val fiatText = stringResByDynamicCurrencyNumber(state.getOriginFiatAmount() ?: 0, FiatCurrency.USD.symbol)

        return SwapAmountTextState(
            token =
                when (state.swapDirection) {
                    SWAP_FROM_ZEC -> {
                        assetCard(state, onSwapAssetPickerClick)
                    }

                    SWAP_INTO_ZEC -> {
                        AssetCardState.Data(
                            token = stringRes(cash.z.ecc.sdk.ext.R.string.zcash_token_zec),
                            bigIcon = imageRes(R.drawable.ic_zec_round_full),
                            smallIcon = imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded),
                            onClick = null
                        )
                    }
                },
            title = stringRes(R.string.swapAndPay_to),
            subtitle = null,
            text = when {
                unavailable ->
                    stringRes(co.electriccoin.zcash.ui.design.R.string.fiat_currency_conversion_rate_unavailable)
                state.currencyType == TOKEN -> stringResByDynamicNumber(displayAmount)
                else -> fiatText
            },
            secondaryText = when {
                unavailable -> null
                state.currencyType == TOKEN -> fiatText
                state.swapAsset == null -> stringResByDynamicNumber(displayAmount)
                else -> stringResByDynamicCurrencyNumber(
                    displayAmount, state.destinationAsset?.tokenTicker.orEmpty()
                )
            }
        )
    }

    private fun createSlippageState(
        state: SwapInternalState,
        onSlippageClick: (BigDecimal?) -> Unit
    ): ButtonState {
        val amount = state.slippage
        return ButtonState(
            text = stringResByNumber(amount, minDecimals = 0) + stringRes("%"),
            trailingIcon = R.drawable.ic_swap_slippage,
            onClick = { onSlippageClick(state.getOriginFiatAmount()) },
            isEnabled = !state.isRequestingQuote
        )
    }

    private fun createErrorFooterState(state: SwapInternalState): SwapErrorFooterState? {
        if (state.swapAssets.error == null || state.isEphemeralAddressLocked) return null

        val isServiceUnavailableError =
            state.swapAssets.error is ResponseException &&
                state.swapAssets.error.response.status
                    .isServiceUnavailable()

        return SwapErrorFooterState(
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

    @Suppress("CyclomaticComplexMethod")
    private fun createPrimaryButtonState(
        textField: SwapAmountTextFieldState,
        state: SwapInternalState,
        onRequestSwapQuoteClick: (amount: BigDecimal, fiatAmount: BigDecimal?, address: String) -> Unit,
        onTryAgainClick: () -> Unit
    ): ButtonState? {
        if (state.swapAssets.error is ResponseException &&
            state.swapAssets.error.response.status
                .isServiceUnavailable()
        ) {
            return null
        }

        val amount = state.getOriginTokenAmount()
        val isWaitingForPrices =
            state.swapAssets.isLoading &&
                (state.swapAsset?.usdPrice == null || state.swapAssets.zecAsset?.usdPrice == null)
        return ButtonState(
            text =
                when {
                    state.isEphemeralAddressLocked -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_status_processing)
                    }

                    state.swapAssets.error != null -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain)
                    }

                    isWaitingForPrices -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.general_loading)
                    }

                    else -> {
                        stringRes(R.string.swapAndPay_getQuote)
                    }
                },
            style = if (state.swapAssets.error != null) ButtonStyle.DESTRUCTIVE1 else null,
            onClick = {
                if (state.swapAssets.error != null) {
                    onTryAgainClick()
                } else {
                    val address = state.selectedContact?.address ?: state.addressText
                    amount?.takeIf { it.signum() > 0 && !textField.isError }?.let {
                        onRequestSwapQuoteClick(it, state.getOriginFiatAmount(), address)
                    }
                }
            },
            isEnabled =
                when {
                    state.isEphemeralAddressLocked -> {
                        false
                    }

                    state.swapAssets.error != null -> {
                        !state.swapAssets.isLoading || state.swapAssets.data != null
                    }

                    else -> {
                        state.swapAssets.data != null &&
                            state.swapAsset != null &&
                            state.swapAsset.usdPrice?.signum() == 1 &&
                            state.swapAssets.zecAsset?.usdPrice?.signum() == 1 &&
                            !textField.isError &&
                            amount != null &&
                            amount > BigDecimal(0) &&
                            (state.addressText.isNotBlank() || state.selectedContact != null) &&
                            validateSwapRecipient(
                                state.selectedContact?.address ?: state.addressText,
                                state.swapAsset.chainTicker,
                                state.swapAsset.tokenTicker,
                                state.selectedContact?.blockchain?.chainTicker,
                                allowPaymentAmount = false
                            ).isValid &&
                            !state.isRequestingQuote
                    }
                },
            isLoading =
                state.isEphemeralAddressLocked ||
                    state.isRequestingQuote ||
                    isWaitingForPrices
        )
    }

    private fun createAddressState(state: SwapInternalState, onAddressChange: (String) -> Unit): TextFieldState {
        val text = state.addressText

        return TextFieldState(
            error =
                validateSwapRecipient(
                    state.selectedContact?.address ?: text,
                    state.swapAsset?.chainTicker,
                    state.swapAsset?.tokenTicker,
                    state.selectedContact?.blockchain?.chainTicker,
                    allowPaymentAmount = false
                ).errorText(state.swapAsset?.chainTicker),
            value = stringRes(text),
            onValueChange = onAddressChange,
            isEnabled = !state.isRequestingQuote
        )
    }

    private fun createListItems(state: SwapInternalState): List<SimpleListItemState> {
        val zecToAssetExchangeRate = state.getZecToDestinationAssetExchangeRate()
        val assetTokenTicker = state.swapAsset?.tokenTicker
        return if (zecToAssetExchangeRate == null || assetTokenTicker == null) {
            listOf(
                SimpleListItemState(
                    title = stringRes(R.string.swapAndPay_rate),
                    text = null
                )
            )
        } else {
            listOf(
                SimpleListItemState(
                    title = stringRes(R.string.swapAndPay_rate),
                    text =
                        stringRes(
                            R.string.swap_zec_exchange_rate,
                            CURRENCY_TICKER,
                            stringResByDynamicCurrencyNumber(zecToAssetExchangeRate, assetTokenTicker)
                        )
                )
            )
        }
    }
}

private data class SwapInternalState(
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
    override val isEphemeralAddressLocked: Boolean
) : InternalState {
    constructor(original: InternalState) : this(
        account = original.account,
        swapAsset = original.swapAsset,
        currencyType = original.currencyType,
        amountTextState = original.amountTextState,
        addressText = original.addressText,
        slippage = original.slippage,
        swapAssets = original.swapAssets,
        isRequestingQuote = original.isRequestingQuote,
        selectedContact = original.selectedContact,
        swapDirection = original.swapDirection,
        isEphemeralAddressLocked = original.isEphemeralAddressLocked
    )

    val originAsset: SwapAsset? =
        when (swapDirection) {
            SWAP_FROM_ZEC -> swapAssets.zecAsset
            SWAP_INTO_ZEC -> swapAsset
        }

    val destinationAsset: SwapAsset? =
        when (swapDirection) {
            SWAP_FROM_ZEC -> swapAsset
            SWAP_INTO_ZEC -> swapAssets.zecAsset
        }

    fun getTotalSpendableFiatBalance(paymentAmount: Zatoshi): BigDecimal? {
        val price = swapAssets.zecAsset?.usdPrice?.takeIf { it.signum() > 0 } ?: return null
        return paymentAmount.value.toBigDecimal().divide(Conversions.ONE_ZEC_IN_ZATOSHI).multiply(price)
    }

    fun getOriginFiatAmount(): BigDecimal? =
        when (currencyType) {
            TOKEN -> {
                val tokenAmount = amountTextState.amount
                val usdPrice = originAsset?.usdPrice?.takeIf { it.signum() > 0 }
                if (tokenAmount == null || usdPrice == null) {
                    null
                } else {
                    tokenAmount.multiply(usdPrice)
                }
            }

            FIAT -> {
                amountTextState.amount
            }
        }

    fun getOriginTokenAmount(): BigDecimal? {
        val fiatAmount = amountTextState.amount
        return when (currencyType) {
            TOKEN -> {
                fiatAmount
            }

            FIAT -> {
                val asset = originAsset ?: return null
                val usdPrice = asset.usdPrice?.takeIf { it.signum() > 0 }
                if (fiatAmount == null || usdPrice == null) {
                    null
                } else {
                    fiatAmount.divide(usdPrice, asset.decimals, RoundingMode.DOWN)
                }
            }
        }
    }

    fun getDestinationAssetAmount(): BigDecimal? {
        val amountToken = getOriginTokenAmount()
        val originUsdPrice = originAsset?.usdPrice?.takeIf { it.signum() > 0 }
        val destinationUsdPrice = destinationAsset?.usdPrice?.takeIf { it.signum() > 0 }
        return if (amountToken == null || originUsdPrice == null || destinationUsdPrice == null) {
            null
        } else {
            amountToken
                .multiply(originUsdPrice, MathContext.DECIMAL128)
                .divide(destinationUsdPrice, MathContext.DECIMAL128)
        }
    }

    fun getZecToDestinationAssetExchangeRate(): BigDecimal? {
        val zec = swapAssets.zecAsset?.usdPrice?.takeIf { it.signum() > 0 }
        val asset = swapAsset?.usdPrice?.takeIf { it.signum() > 0 }
        return if (zec == null || asset == null) null else zec.divide(asset, MathContext.DECIMAL128)
    }
}

@Suppress("MagicNumber")
internal fun BigDecimal.convertZecToZatoshi(): Zatoshi =
    Zatoshi(
        this
            .coerceIn(BigDecimal(0), BigDecimal(21_000_000))
            .multiply(Conversions.ONE_ZEC_IN_ZATOSHI, MathContext.DECIMAL128)
            .toLong()
            .absoluteValue
    )

/**
 * The [SwapVM] callbacks wired into [SwapState]. Bundled into a named type so [SwapVMMapper.createState]
 * stays a 2-arg call — adding/reordering a callback can't silently misroute the others (the VM tests
 * capture this object and match callbacks by name, not positional index).
 */
internal data class SwapStateCallbacks(
    val onBack: () -> Unit,
    val onSwapInfoClick: () -> Unit,
    val onSwapAssetPickerClick: () -> Unit,
    val onSwapCurrencyTypeClick: (BigDecimal?) -> Unit,
    val onSlippageClick: (BigDecimal?) -> Unit,
    val onRequestSwapQuoteClick: (amount: BigDecimal, fiatAmount: BigDecimal?, address: String) -> Unit,
    val onTryAgainClick: () -> Unit,
    val onAddressChange: (String) -> Unit,
    val onTextFieldChange: (NumberTextFieldInnerState) -> Unit,
    val onQrCodeScannerClick: () -> Unit,
    val onAddressBookClick: () -> Unit,
    val onDeleteSelectedContactClick: () -> Unit,
    val onBalanceButtonClick: () -> Unit,
    val onChangeButtonClick: () -> Unit,
    val onAddressClick: () -> Unit,
)
