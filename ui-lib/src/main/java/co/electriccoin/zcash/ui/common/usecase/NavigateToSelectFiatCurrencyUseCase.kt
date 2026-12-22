package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs

/**
 * Opens the currency conversion picker and suspends until the user either picks a [FiatCurrency]
 * or dismisses the picker. The picked currency is simply returned to the caller; it is NOT persisted
 * here (persistence happens only when the user taps Save / Enable). Modeled on
 * [NavigateToSelectSwapBlockchainUseCase].
 */
class NavigateToSelectFiatCurrencyUseCase(
    navigationRouter: NavigationRouter
) {
    internal val requests = PickerRequests<FiatCurrency>(navigationRouter)

    suspend operator fun invoke(selected: FiatCurrency?): FiatCurrency? {
        // A missing preference defaults to USD, so the picker always highlights a concrete currency.
        val args = CurrencyConversionPickerArgs(selectedCode = (selected ?: FiatCurrency.USD).code)
        return requests.open(args.requestId, args)
    }

    fun onSelectionCancelled(args: CurrencyConversionPickerArgs) = requests.finish(args.requestId, null)

    fun onSelected(fiatCurrency: FiatCurrency, args: CurrencyConversionPickerArgs) {
        requests.finish(args.requestId, fiatCurrency)
    }
}
