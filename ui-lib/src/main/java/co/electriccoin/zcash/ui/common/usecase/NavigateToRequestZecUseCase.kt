package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs

class NavigateToRequestZecUseCase(
    private val navigationRouter: NavigationRouter,
    private val exchangeRateRepository: ExchangeRateRepository,
) {
    operator fun invoke(addressTypeOrdinal: Int = ReceiveAddressType.Unified.ordinal) {
        val args = RequestArgs(addressTypeOrdinal)
        if (hasExchangeRateError()) {
            navigationRouter.forward(args, ExchangeRateUnavailableArgs)
        } else {
            navigationRouter.forward(args)
        }
    }

    internal fun openFrom(
        entryId: String,
        addressTypeOrdinal: Int,
        permits: () -> Boolean,
        warnReuse: Boolean = false,
    ) =
        navigationRouter.navigateFromVisit(entryId, permits) {
            val destinations = routes(addressTypeOrdinal)
            NavigationCommand.Forward(if (warnReuse) destinations + AddressReuseArgs else destinations)
        }

    private fun routes(addressTypeOrdinal: Int): List<Any> {
        val args = RequestArgs(addressTypeOrdinal)
        return if (hasExchangeRateError()) listOf(args, ExchangeRateUnavailableArgs) else listOf(args)
    }

    private fun hasExchangeRateError(): Boolean {
        val state = exchangeRateRepository.state.value as? ExchangeRateState.Data ?: return false
        return state.error != null && state.expectedCurrency != FiatCurrency.USD
    }
}
