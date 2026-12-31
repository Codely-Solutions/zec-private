package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.failedAlternativeCurrency
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.send.Send

class NavigateToSendUseCase(
    private val navigationRouter: NavigationRouter,
    private val exchangeRateRepository: ExchangeRateRepository,
    private val rejectIfSelectedAccountCannotSpend: RejectIfSelectedAccountCannotSpendUseCase,
) {
    /**
     * A selected account that cannot spend gets the unsupported-operation error instead of the
     * send form.
     */
    suspend operator fun invoke() {
        if (rejectIfSelectedAccountCannotSpend()) return
        if (exchangeRateRepository.state.value.failedAlternativeCurrency() != null) {
            navigationRouter.forward(Send(), ExchangeRateUnavailableArgs)
        } else {
            navigationRouter.forward(Send())
        }
    }
}
