package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs

/** Returns the currency to the caller, which saves it on explicit confirmation. */
class NavigateToSelectFiatCurrencyUseCase(navigationRouter: NavigationRouter) {
    internal val requests = PickerRequests<FiatCurrency>(navigationRouter)

    suspend operator fun invoke(selected: FiatCurrency?, sourceEntryId: String? = null): FiatCurrency? {
        val args = CurrencyConversionPickerArgs(selectedCode = (selected ?: FiatCurrency.USD).code)
        return requests.open(args.requestId, args, sourceEntryId)
    }

    suspend fun onSelectionCancelled(args: CurrencyConversionPickerArgs) = requests.close(args.requestId)

    suspend fun onSelected(fiatCurrency: FiatCurrency, args: CurrencyConversionPickerArgs) =
        requests.close(args.requestId, fiatCurrency)
}
