package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.forwardFrom
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.send.Send

class NavigateToSendUseCase(
    private val navigationRouter: NavigationRouter,
    private val exchangeRateRepository: ExchangeRateRepository,
    private val rejectIfSelectedAccountCannotSpend: RejectIfSelectedAccountCannotSpendUseCase,
    private val accounts: AccountDataSource,
) {
    /**
     * A selected account that cannot spend gets the unsupported-operation error instead of the
     * send form.
     */
    suspend operator fun invoke(sourceEntryId: String? = null, canNavigate: () -> Boolean = { true }) {
        if (!canNavigate()) return
        val canUseAccount = accounts.captureFundingAccount(sourceEntryId)
        val permits = { canNavigate() && canUseAccount() }
        if (rejectIfSelectedAccountCannotSpend { route -> forwardFrom(sourceEntryId, permits) { route } }) return
        navigationRouter.commitFrom(sourceEntryId, permits) {
            val routes = if (hasExchangeRateError()) listOf(Send(), ExchangeRateUnavailableArgs) else listOf(Send())
            NavigationCommand.Forward(routes)
        }
    }

    private fun hasExchangeRateError(): Boolean {
        val state = exchangeRateRepository.state.value as? ExchangeRateState.Data ?: return false
        return state.error != null && state.expectedCurrency != FiatCurrency.USD
    }
}
