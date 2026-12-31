package co.electriccoin.zcash.ui.screen.exchangerateunavailable

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.PreferenceChoiceSave
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateUseCase
import co.electriccoin.zcash.ui.common.wallet.failedAlternativeCurrency
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByFiatDisplayName
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class ExchangeRateUnavailableVM(
    private val navigationRouter: NavigationRouter,
    private val optInExchangeRate: OptInExchangeRateUseCase,
    exchangeRateRepository: ExchangeRateRepository,
) : ViewModel() {
    private val rates = exchangeRateRepository.state
    private val original = rates.value.failedAlternativeCurrency()
    private val choice = PreferenceChoiceSave(viewModelScope) {
        if (original != null && rates.value.failedAlternativeCurrency() == original) {
            optInExchangeRate(optIn = true, fiatCurrency = FiatCurrency.USD)
        }
    }

    val state: StateFlow<ExchangeRateUnavailableState> =
        combine(rates, choice.pending) { rate, saving ->
            createState(rate.failedAlternativeCurrency(), saving != null)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), createState(original, false))

    private fun createState(expectedCurrency: FiatCurrency?, saving: Boolean): ExchangeRateUnavailableState {
        if (expectedCurrency == null || original != expectedCurrency) {
            return ExchangeRateUnavailableState(
                title = stringRes(R.string.currencyConversion_title),
                subtitle = stringRes(R.string.currency_keep_preference),
                switchToUsdButton = null,
                continueInZecButton = ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                    onClick = ::onContinueInZec,
                ),
                onBack = ::onContinueInZec,
            )
        }
        return ExchangeRateUnavailableState(
            title = stringRes(R.string.send_currencyUnavailable_title, expectedCurrency.code),
            subtitle =
                stringRes(
                    R.string.send_currencyUnavailable_desc,
                    stringResByFiatDisplayName(expectedCurrency)
                ),
            switchToUsdButton =
                ButtonState(
                    text = stringRes(R.string.send_currencyUnavailable_switchToUSD),
                    style = ButtonStyle.PRIMARY,
                    isLoading = saving,
                    isEnabled = !saving,
                    onClick = ::onSwitchToUsd
                ),
            continueInZecButton =
                ButtonState(
                    text = stringRes(R.string.send_currencyUnavailable_continueInZEC),
                    style = ButtonStyle.SECONDARY,
                    onClick = ::onContinueInZec
                ),
            onBack = ::onContinueInZec,
        )
    }

    private fun onSwitchToUsd() {
        if (original != null && rates.value.failedAlternativeCurrency() == original) choice.save(true)
    }

    private fun onContinueInZec() {
        choice.cancel()
        navigationRouter.back()
    }
}
