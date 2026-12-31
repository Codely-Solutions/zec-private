package co.electriccoin.zcash.ui.screen.balances.breakdown

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.common.wallet.fiatFor
import cash.z.ecc.android.sdk.ext.convertZatoshiToZec
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.BalancePools
import co.electriccoin.zcash.ui.common.usecase.GetBalancePoolsUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlin.time.Duration

class BalanceBreakdownVM(
    getBalancePools: GetBalancePoolsUseCase,
    exchangeRateRepository: ExchangeRateRepository,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    val state: StateFlow<BalanceBreakdownState> =
        combine(
            getBalancePools.observe(),
            exchangeRateRepository.state,
        ) { pools, exchangeRate ->
            createState(pools, exchangeRate)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, Duration.ZERO),
            initialValue = createState(null, ExchangeRateState.OptedOut)
        )

    private fun createState(pools: BalancePools?, exchangeRate: ExchangeRateState): BalanceBreakdownState {
        return BalanceBreakdownState(
            title = stringRes(R.string.balance_breakdown_title),
            subtitle = if (pools == null) {
                stringRes(co.electriccoin.zcash.ui.design.R.string.general_loading)
            } else if (pools.viewOnly) {
                stringRes(R.string.balance_spending_unavailable)
            } else {
                stringRes(R.string.balance_breakdown_subtitle)
            },
            locked = pools?.locked?.takeIf { it.value > 0 },
            total = pools?.let { poolItem(R.string.balance_breakdown_total, it.total, exchangeRate) },
            pools = pools?.let {
                listOf(
                    poolItem(R.string.balance_breakdown_pool_ironwood, it.ironwood, exchangeRate),
                    poolItem(R.string.balance_breakdown_pool_orchard, it.orchard, exchangeRate),
                    poolItem(R.string.balance_breakdown_pool_sapling, it.sapling, exchangeRate),
                    poolItem(R.string.balance_breakdown_pool_transparent, it.transparent, exchangeRate),
                )
            }.orEmpty(),
            pqTransparent = pools?.pqTransparent?.takeIf { it.value > 0 }?.let {
                poolItem(R.string.balance_breakdown_pool_pq, it, exchangeRate)
            },
            positive =
                ButtonState(
                    text = stringRes(R.string.balance_breakdown_got_it),
                    onClick = ::onBack
                ),
            onBack = ::onBack,
        )
    }

    private fun poolItem(
        titleRes: Int,
        amount: Zatoshi,
        exchangeRate: ExchangeRateState
    ) = BalanceBreakdownItemState(
        title = stringRes(titleRes),
        amount = amount,
        fiat = fiatOf(amount, exchangeRate)
    )

    private fun fiatOf(amount: Zatoshi, exchangeRate: ExchangeRateState): StringResource? {
        val conversion = exchangeRate.usableConversion() ?: return null
        return stringResByDynamicCurrencyNumber(
            amount =
                conversion.fiatFor(amount.convertZatoshiToZec()),
            ticker = conversion.fiatCurrency.symbol,
            tickerLocation = TickerLocation.BEFORE
        )
    }

    private fun onBack() = navigationRouter.back()
}
