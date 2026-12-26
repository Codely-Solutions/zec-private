package co.electriccoin.zcash.ui.screen.balances

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ownedTotal
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.BalancePools
import co.electriccoin.zcash.ui.common.usecase.GetBalancePoolsUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownArgs
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceArgs
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class BalanceWidgetVM(
    private val args: BalanceWidgetArgs,
    accountDataSource: AccountDataSource,
    exchangeRateRepository: ExchangeRateRepository,
    getBalancePools: GetBalancePoolsUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    val state: StateFlow<BalanceWidgetState> =
        combine(
            accountDataSource.selectedAccount,
            exchangeRateRepository.state,
            getBalancePools.observe(),
        ) { account, exchangeRateUsd, pools ->
            createState(account, exchangeRateUsd, pools)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue =
                createState(
                    account = accountDataSource.allAccounts.value?.firstOrNull { it.isSelected },
                    exchangeRate = exchangeRateRepository.state.value,
                    pools = null,
                )
        )

    private fun createState(
        account: WalletAccount?,
        exchangeRate: ExchangeRateState,
        pools: BalancePools?,
    ) = BalanceWidgetState(
        totalBalance = pools?.takeIf { it.owner == account?.sdkAccount?.accountUuid }?.let {
            if (args.isBalanceBreakdownEnabled) it.total else it.standardTotal
        } ?: if (args.isBalanceBreakdownEnabled) account?.ownedTotal() else account?.totalBalance,
        exchangeRate = if (args.isExchangeRateButtonEnabled) exchangeRate else null,
        button =
            when {
                !args.isBalanceButtonEnabled -> null
                account == null -> null
                else -> createBalanceButtonState(account)
            },
        showDust = args.showDust,
        onBalanceClick =
            if (args.isBalanceBreakdownEnabled && account != null) ::onBalanceClick else null
    )

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun createBalanceButtonState(account: WalletAccount): BalanceButtonState? {
        val isAllShielded = account.isAllShielded ?: return null
        if (isAllShielded) return null

        val b = account.loadedBalances ?: return null

        return when {
            b.totalBalance > b.spendableShieldedBalance &&
                b.isShieldedPending &&
                b.totalShieldedBalance > Zatoshi(0) &&
                b.spendableShieldedBalance == Zatoshi(0) -> {
                BalanceButtonState(
                    icon = R.drawable.ic_balances_expand,
                    text = stringRes(R.string.widget_balances_button_spendable),
                    amount = null,
                    onClick = ::onBalanceButtonClick
                )
            }

            b.totalBalance > b.spendableShieldedBalance &&
                !b.isShieldedPending &&
                b.totalShieldedBalance > Zatoshi(0) &&
                b.spendableShieldedBalance == Zatoshi(0) &&
                b.totalTransparentBalance == Zatoshi(0) -> {
                BalanceButtonState(
                    icon = R.drawable.ic_balances_expand,
                    text = stringRes(R.string.widget_balances_button_spendable),
                    amount = null,
                    onClick = ::onBalanceButtonClick
                )
            }

            b.totalBalance > b.spendableShieldedBalance -> {
                BalanceButtonState(
                    icon = R.drawable.ic_balances_expand,
                    text = stringRes(R.string.widget_balances_button_spendable),
                    amount = b.spendableShieldedBalance,
                    onClick = ::onBalanceButtonClick
                )
            }

            else -> {
                null
            }
        }
    }

    private fun onBalanceButtonClick() = navigationRouter.forward(SpendableBalanceArgs)

    private fun onBalanceClick() = navigationRouter.forward(BalanceBreakdownArgs)
}

data class BalanceWidgetArgs(
    val showDust: Boolean,
    val isBalanceButtonEnabled: Boolean,
    val isExchangeRateButtonEnabled: Boolean,
    val isBalanceBreakdownEnabled: Boolean = false,
)
