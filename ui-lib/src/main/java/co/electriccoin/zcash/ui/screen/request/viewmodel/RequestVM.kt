package co.electriccoin.zcash.ui.screen.request.viewmodel

import android.app.Application
import co.electriccoin.zcash.ui.common.usecase.asPaymentLink
import co.electriccoin.zcash.ui.common.usecase.shareWalletText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.GetZcashCurrencyProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321BuildUriUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.qrcode.ext.ReceivingSelection
import co.electriccoin.zcash.ui.screen.qrcode.ext.fromReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.request.ext.toBigDecimalLocalized
import co.electriccoin.zcash.ui.screen.request.model.AmountState
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.OnAmount
import co.electriccoin.zcash.ui.screen.request.model.QrCodeState
import co.electriccoin.zcash.ui.screen.request.model.Request
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestStage
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import co.electriccoin.zcash.ui.screen.request.model.formatRequestZec
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions")
class RequestVM(
    private val addressTypeOrdinal: Int,
    private val entryId: String,
    private val application: Application,
    private val exchangeRateRepository: ExchangeRateRepository,
    getZcashCurrency: GetZcashCurrencyProvider,
    zip321BuildUriUseCase: Zip321BuildUriUseCase,
    accounts: AccountDataSource,
    access: AppAccessSession,
    writes: WalletWriteAccess,
    private val navigationRouter: NavigationRouter,
    private val shareQR: ShareQRUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val observeAccountIcon: ObserveAccountIconUseCase,
    private val viewOnlyContent: ViewOnlyContent,
) : ViewModel() {
    companion object {
        private const val DEFAULT_MEMO = ""
        private const val DEFAULT_URI = ""
    }

    private val decimalFormatSymbols: DecimalFormatSymbols
        get() = DecimalFormatSymbols(NUMBER_FORMAT_LOCALE)

    private val decimal: String
        get() = Regex.escape(decimalFormatSymbols.decimalSeparator.toString())

    private val defaultAmount = application.getString(R.string.request_amount_empty)

    internal val request =
        MutableStateFlow(
            Request(
                amountState =
                    AmountState(
                        amount = defaultAmount,
                        currency = RequestCurrency.ZEC,
                        isValid = null
                    ),
                memoState = MemoState.Valid(DEFAULT_MEMO, 0, defaultAmount),
                qrCodeState = QrCodeState(DEFAULT_URI, defaultAmount, DEFAULT_MEMO),
            )
        )

    // Reopening the same step must retire its old callbacks even when the draft is unchanged.
    private class Step(val stage: RequestStage)

    private val step = MutableStateFlow(Step(RequestStage.AMOUNT))

    internal val visit = MutableStateFlow<ScreenVisit?>(null)
    private val emptyRequest = request.value

    private val receivers = ReceivingSelection(accounts, addressTypeOrdinal)

    private data class Owner(
        val receiver: ReceivingSelection.Receiver,
        val generation: Long,
        val grant: AppAccessSession.Grant,
    )

    private var owner: Owner? = null

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val state = combine(receivers.changes, access.grant, writes.version) { receiver, grant, generation ->
        val account = receiver?.account
        val address = account?.takeIf { access.permits(grant) && writes.permits(generation) }
            ?.fromReceiveAddressType(addressTypeOrdinal)
        val selected = if (account == null || address == null || grant == null) null else {
            Owner(receiver, generation, grant)
        }
        val current = account?.takeIf { access.permits(grant) && writes.permits(generation) }
        Triple(current, address, selected)
    }.flatMapLatest { (account, walletAddress, selected) ->
        if (selected != owner) {
            request.value = emptyRequest
            step.value = Step(RequestStage.AMOUNT)
        }
        owner = selected
        if (account == null || walletAddress == null || selected == null) {
            return@flatMapLatest flowOf(if (account == null) RequestState.Loading else RequestState.Unavailable)
        }
        // A rename updates the local label without discarding the invoice or changing its URI.
        val names = accounts.allAccounts.map { rows ->
            rows?.singleOrNull { it.isSelected && it.sdkAccount.accountUuid == account.sdkAccount.accountUuid }?.name
        }.distinctUntilChanged()
        combine(
            request,
            step,
            exchangeRateRepository.state,
            visit,
            observeAccountIcon.observeAll().combine(names) { colors, name -> colors to name }
        ) { request, currentStep, exchangeRateUsd, screen, (colors, name) ->
            val ownsWallet = {
                access.permits(selected.grant) && writes.permits(selected.generation) &&
                    receivers.permits(selected.receiver)
            }
            val canEdit = {
                screen?.isCurrent() == true && visit.value === screen && ownsWallet() &&
                    owner === selected && step.value === currentStep
            }
            val allowed = { canEdit() && this.request.value === request }
            if (!allowed()) return@combine RequestState.Loading

            when (currentStep.stage) {
                RequestStage.AMOUNT -> {
                    val entered = request.amountState
                    val conversion = requestRate(exchangeRateUsd, entered)
                    RequestState.Amount(
                        request = request,
                        exchangeRateState = displayRate(exchangeRateUsd, entered, conversion),
                        zcashCurrency = getZcashCurrency(),
                        onAmount = {
                            val latest = this.request.value.amountState
                            if (canEdit() && latest.currency == entered.currency &&
                                latest.fiatCurrency == entered.fiatCurrency
                            ) {
                                onAmount(it)
                            }
                        },
                        onSwitch = { currency ->
                            val latest = requestRate(exchangeRateRepository.state.value, entered)
                            if (allowed() && ownsAmount(entered) && latest == conversion) {
                                onSwitch(conversion, currency)
                            }
                        },
                        onBack = { if (allowed()) onBack() },
                        canContinue = entered.validZecAmount(conversion) != null,
                        onStartZecAmount = unavailableRateAction(entered, conversion)?.let { action ->
                            { if (allowed()) action() }
                        },
                    ) { if (allowed()) onNextClick(walletAddress, zip321BuildUriUseCase, entered, conversion) }
                }

                RequestStage.MEMO -> {
                    RequestState.Memo(
                        icon =
                            if (account is ZodlAccount) {
                                imageRes(R.drawable.ic_zec_round_full)
                            } else {
                                observeAccountIcon.iconOf(colors, account)
                            },
                        walletAddress = walletAddress,
                        request = request,
                        onMemo = {
                            if (canEdit() && this.request.value.memoState.zecAmount == it.zecAmount) onMemo(it)
                        },
                        onDone = { if (allowed()) onMemoDone(walletAddress.address, zip321BuildUriUseCase) },
                        onBack = { if (allowed()) onBack() },
                        zcashCurrency = getZcashCurrency(),
                    )
                }

                RequestStage.QR_CODE -> {
                    RequestState.QrCode(
                        accountName = name ?: return@combine RequestState.Loading,
                        receiverNotice = if (account.isSpendable) null else viewOnlyContent.receiveNotice,
                        icon =
                            if (walletAddress is WalletAddress.Transparent) {
                                R.drawable.ic_zec_qr_transparent
                            } else {
                                R.drawable.ic_zec_qr_shielded
                            },
                        walletAddress = walletAddress,
                        request = request,
                        onSharePaymentLink = {
                            viewModelScope.launch {
                                val uri = request.qrCodeState.requestUri.asPaymentLink() ?: return@launch
                                application.shareWalletText(
                                    writes, uri, R.string.request_share_link, R.string.request_link_failed, allowed
                                )
                            }
                        },
                        onCopyPaymentLink = {
                            val uri = request.qrCodeState.requestUri
                            if (allowed() && uri.isNotBlank()) copyToClipboard(uri)
                        },
                        onQrCodeShare = {
                            viewModelScope.launch {
                                val uri = request.qrCodeState.requestUri
                                if (!allowed() || uri.isBlank()) return@launch
                                shareQR(
                                    qrData = uri,
                                    isAllowed = allowed,
                                    shareText = stringRes(R.string.qr_code_share_chooser_text, CURRENCY_TICKER),
                                    sharePickerText =
                                        stringRes(R.string.request_qr_code_share_chooser_title, CURRENCY_TICKER),
                                    filenamePrefix = TEMP_FILE_NAME_PREFIX,
                                    centerIcon =
                                        if (walletAddress is WalletAddress.Transparent) {
                                            R.drawable.ic_zec_qr_transparent
                                        } else {
                                            R.drawable.ic_zec_qr_shielded
                                        }
                                )
                            }
                        },
                        onBack = { if (allowed()) onBack() },
                        onClose = { if (allowed()) onClose() },
                        zcashCurrency = getZcashCurrency(),
                    )
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RequestState.Loading)

    private fun onNextClick(
        walletAddress: WalletAddress,
        zip321BuildUriUseCase: Zip321BuildUriUseCase,
        entered: AmountState,
        displayedConversion: FiatCurrencyConversion?,
    ) {
        val conversion = requestRate(exchangeRateRepository.state.value, entered)
        val matchesRate = entered.currency == RequestCurrency.ZEC || conversion == displayedConversion
        val zec = entered.validZecAmount(conversion)?.takeIf { matchesRate && ownsAmount(entered) } ?: return
        val formatted = if (entered.currency == RequestCurrency.ZEC) entered.amount else {
            zec.formatRequestZec(application)
        }
        when (walletAddress) {
            is WalletAddress.Transparent -> onAmountAndMemoDone(walletAddress.address, zip321BuildUriUseCase, formatted)
            is WalletAddress.Unified, is WalletAddress.Sapling -> onAmountDone(formatted)
            else -> error("Unexpected address type")
        }
    }

    private fun ownsAmount(entered: AmountState) =
        step.value.stage == RequestStage.AMOUNT && request.value.amountState === entered

    private fun requestRate(state: ExchangeRateState, entered: AmountState): FiatCurrencyConversion? {
        return state.usableConversion()?.takeIf {
            entered.currency != RequestCurrency.FIAT || entered.fiatCurrency == it.fiatCurrency
        }
    }

    private fun displayRate(
        state: ExchangeRateState,
        entered: AmountState,
        conversion: FiatCurrencyConversion?,
    ): ExchangeRateState {
        val rate = state as? ExchangeRateState.Data
        if (entered.currency == RequestCurrency.ZEC) return rate?.copy(currencyConversion = conversion) ?: state
        val fiat = entered.fiatCurrency ?: FiatCurrency.USD
        return rate?.copy(currencyConversion = conversion, expectedCurrency = fiat) ?: ExchangeRateState.Data(
            isLoading = false,
            isRefreshEnabled = false,
            expectedCurrency = fiat,
            onRefresh = {},
        )
    }

    private fun unavailableRateAction(entered: AmountState, conversion: FiatCurrencyConversion?): (() -> Unit)? {
        if (entered.currency != RequestCurrency.FIAT || conversion != null) return null
        return {
            if (ownsAmount(entered) && requestRate(exchangeRateRepository.state.value, entered) == null) {
                request.update { it.copy(amountState = AmountState(defaultAmount, RequestCurrency.ZEC, null)) }
            }
        }
    }

    private fun onAmount(onAmount: OnAmount) {
        request.update { draft ->
            val current = draft.amountState
            val value = current.amount
            // Only a fixed input limit can stop edits. A new fiat rate could revalidate a shortened amount.
            if (onAmount != OnAmount.Delete && current.isValid == false) return@update draft
            val edited = when (onAmount) {
                is OnAmount.Number -> {
                    value.takeUnless { it == defaultAmount }.orEmpty() + onAmount.number
                }
                is OnAmount.Delete -> value.dropLast(1).ifEmpty { defaultAmount }
                is OnAmount.Separator -> if (value.contains(onAmount.separator)) value else value + onAmount.separator
            }
            val valid = when {
                !edited.matches(allowedNumberFormatValidationRegex) -> false
                edited.matches(defaultAmountValidationRegex) -> null
                else -> true
            }
            draft.copy(amountState = current.copy(amount = edited, isValid = valid))
        }
    }

    private val defaultAmountValidationRegex = "^[${defaultAmount}$decimal]*$".toRegex()
    private val allowedNumberFormatValidationRegex = Regex("[0-9]{1,18}(?:$decimal[0-9]{0,8})?")

    internal fun onBack() {
        when (step.value.stage) {
            RequestStage.AMOUNT -> {
                onClose()
            }

            RequestStage.MEMO -> {
                step.value = Step(RequestStage.AMOUNT)
            }

            RequestStage.QR_CODE -> {
                when (ReceiveAddressType.fromOrdinal(addressTypeOrdinal)) {
                    null -> onClose()
                    ReceiveAddressType.Transparent -> step.value = Step(RequestStage.AMOUNT)
                    ReceiveAddressType.Unified, ReceiveAddressType.Sapling -> step.value = Step(RequestStage.MEMO)
                }
            }
        }
    }

    private fun onClose() {
        val screen = visit.value ?: return
        val currentStep = step.value
        navigationRouter.navigateFromVisit(entryId, {
            screen.isCurrent() && visit.value === screen && step.value === currentStep
        }) { NavigationCommand.Back }
    }

    private fun onAmountDone(zecAmount: String) {
        request.update { it.copy(memoState = MemoState.new(it.memoState.text, zecAmount)) }
        step.value = Step(RequestStage.MEMO)
    }

    private fun onMemoDone(address: String, zip321BuildUriUseCase: Zip321BuildUriUseCase) {
        if (!request.value.memoState.isValid()) return
        request.update {
            it.copy(
                qrCodeState =
                    QrCodeState(
                        requestUri =
                            createZip321Uri(
                                address = address,
                                amount = it.memoState.zecAmount,
                                memo = it.memoState.text,
                                zip321BuildUriUseCase = zip321BuildUriUseCase
                            ),
                        zecAmount = it.memoState.zecAmount,
                        memo = it.memoState.text,
                    )
            )
        }
        step.value = Step(RequestStage.QR_CODE)
    }

    private fun onAmountAndMemoDone(
        address: String,
        zip321BuildUriUseCase: Zip321BuildUriUseCase,
        qrCodeAmount: String,
    ) {
        request.update {
            it.copy(
                qrCodeState =
                    QrCodeState(
                        requestUri =
                            createZip321Uri(
                                address = address,
                                amount = qrCodeAmount,
                                memo = DEFAULT_MEMO,
                                zip321BuildUriUseCase = zip321BuildUriUseCase
                            ),
                        zecAmount = qrCodeAmount,
                        memo = DEFAULT_MEMO,
                    )
            )
        }

        step.value = Step(RequestStage.QR_CODE)
    }

    private fun onSwitch(
        conversion: FiatCurrencyConversion?,
        onSwitchTo: RequestCurrency
    ) {
        val amount = request.value.amountState
        if (conversion == null || amount.currency == onSwitchTo || amount.exceedsLimit(conversion)) return

        request.update {
            val newAmount =
                when (onSwitchTo) {
                    RequestCurrency.FIAT -> {
                        it.amountState.toFiatString(
                            context = application.applicationContext,
                            conversion = conversion
                        )
                    }

                    RequestCurrency.ZEC -> {
                        it.amountState.validZecAmount(conversion)?.formatRequestZec(application)
                            ?: it.amountState.toZecString(conversion, application)
                    }
                }

            // Keep display grouping out of the editable buffer when switching currencies.
            val editable = newAmount.replace(decimalFormatSymbols.groupingSeparator.toString(), "")
            it.copy(
                amountState =
                    if (editable.contains(defaultAmountValidationRegex)) {
                        AmountState(defaultAmount, onSwitchTo, null, conversion.fiatCurrency)
                    } else {
                        it.amountState.copy(
                            amount = editable,
                            currency = onSwitchTo,
                            fiatCurrency = conversion.fiatCurrency,
                        )
                    }
            )
        }
    }

    private fun onMemo(memoState: MemoState) = request.update { it.copy(memoState = memoState) }

    private fun createZip321Uri(
        address: String,
        amount: String,
        memo: String,
        zip321BuildUriUseCase: Zip321BuildUriUseCase,
    ): String {
        val amountNumber = amount.toBigDecimalLocalized()
        return if (amountNumber == null) {
            Twig.error { "Unexpected amount state" }
            DEFAULT_URI
        } else {
            zip321BuildUriUseCase.invoke(
                address = address,
                amount = amountNumber,
                memo = memo
            )
        }
    }
}



private const val TEMP_FILE_NAME_PREFIX = "zip_321_request_qr_" // NON-NLS
