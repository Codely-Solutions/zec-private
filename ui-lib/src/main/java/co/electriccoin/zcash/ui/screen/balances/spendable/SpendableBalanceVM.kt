package co.electriccoin.zcash.ui.screen.balances.spendable

import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldVisit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LoadedAccountBalances
import co.electriccoin.zcash.ui.common.model.SHIELDING_THRESHOLD_ZATOSHI
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.stateIn
import kotlin.time.Duration

class SpendableBalanceVM(
    accountDataSource: AccountDataSource,
    private val navigationRouter: NavigationRouter,
    private val shieldFunds: ShieldFundsUseCase,
) : ViewModel() {
    internal val shieldVisit = MutableStateFlow<ShieldVisit?>(null)

    val state =
        combine(accountDataSource.selectedAccount, shieldVisit) { account, visit ->
            createState(account, visit)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, Duration.ZERO),
            initialValue = null
        )

    @Suppress("ReturnCount")
    private fun createState(account: WalletAccount?, visit: ShieldVisit? = null): SpendableBalanceState? {
        if (account == null) return null
        val balances = account.loadedBalances ?: return null
        val canShield = account.isSpendable && balances.isShieldingAvailable
        return SpendableBalanceState(
            title = stringRes(R.string.balances_spendableBalance_title),
            message = if (!account.isSpendable) {
                stringRes(R.string.balance_spending_unavailable)
            } else if (canShield && visit?.syncing == true) {
                stringRes(R.string.private_shield_after_sync)
            } else {
                createMessage(balances, canShield)
            },
            positive = createPositiveButton(canShield),
            onBack = ::onBack,
            rows = if (account.isSpendable) createInfoRows(balances) else emptyList(),
            shieldButton = if (canShield) {
                SpendableBalanceShieldButtonState(
                    amount = balances.shieldableBalance,
                    isEnabled = visit?.syncing != true,
                    onShieldClick = {
                        if (visit?.permits() == true) {
                            shieldFunds(visit.review::confirm, closeCurrentScreen = true) {
                                visit.matches(it, account.sdkAccount.accountUuid, balances.shieldableBalance)
                            }
                        }
                    }
                )
            } else {
                null
            }
        )
    }

    private fun createMessage(
        balances: LoadedAccountBalances,
        canShield: Boolean
    ): StringResource {
        val pending =
            when {
                balances.pendingShieldedBalance > Zatoshi(0) -> {
                    stringRes(R.string.private_balance_pending_confirmations)
                }

                balances.isAllShielded && balances.totalTransparentBalance > Zatoshi(0) -> {
                    stringRes(R.string.private_balance_transparent_remainder)
                }

                balances.isAllShielded -> {
                    stringRes(R.string.balances_everythingDone)
                }

                balances.totalShieldedBalance > balances.spendableShieldedBalance -> {
                    stringRes(R.string.private_balance_not_yet_spendable)
                }

                else -> {
                    null
                }
            }

        val shielding = stringRes(R.string.balances_infoShielding, CURRENCY_TICKER).takeIf { canShield }

        return if (pending != null && shielding != null) {
            pending + stringRes("\n\n") + shielding
        } else {
            pending ?: shielding ?: stringRes("")
        }
    }

    private fun createPositiveButton(canShield: Boolean) =
        ButtonState(
            text =
                if (canShield) {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.balances_dismiss)
                } else {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok)
                },
            onClick = ::onBack
        )

    private fun createInfoRows(
        balances: LoadedAccountBalances
    ): List<SpendableBalanceRowState> {
        val locked = balances.transparentLocked.takeIf { it <= balances.totalTransparentBalance } ?: Zatoshi(0)
        val unlocked = balances.totalTransparentBalance - locked
        return listOfNotNull(
            SpendableBalanceRowState(
                title = stringRes(R.string.balances_spendableBalance),
                icon = imageRes(R.drawable.ic_balance_shield),
                value =
                    stringRes(balances.spendableShieldedBalance)
            ),
            SpendableBalanceRowState(
                title = stringRes(R.string.private_pq_spendable),
                icon = imageRes(R.drawable.ic_transparent_small),
                value = stringRes(balances.spendablePq),
                info = stringRes(R.string.private_pq_spending_help),
            ).takeIf { balances.pqTotal.value > 0 },
            balances.pqTotal.takeIf { it > balances.spendablePq }?.let { total ->
                SpendableBalanceRowState(
                    title = stringRes(R.string.private_pq_unavailable),
                    icon = imageRes(R.drawable.ic_transparent_small),
                    value = stringRes(total - balances.spendablePq),
                    info = stringRes(R.string.private_pq_unavailable_help),
                )
            },
            SpendableBalanceRowState(
                title = stringRes(R.string.private_balance_transparent_row),
                icon = imageRes(R.drawable.ic_transparent_small),
                value = stringRes(unlocked),
                info = stringRes(
                    R.string.private_balance_transparent_help,
                    stringRes(Zatoshi(SHIELDING_THRESHOLD_ZATOSHI))
                ).takeUnless { balances.isShieldingAvailable }
            ).takeIf { unlocked.value > 0 },
            SpendableBalanceRowState(
                title = stringRes(R.string.balance_transparent_locked),
                icon = imageRes(R.drawable.ic_transparent_small),
                value = stringRes(locked),
            ).takeIf { locked.value > 0 },
            SpendableBalanceRowState(
                title = stringRes(R.string.private_locked_funds),
                icon = imageRes(R.drawable.ic_balance_shield),
                value = stringRes(balances.locked),
            ).takeIf { balances.locked.value > 0 },
            when {
                balances.pendingShieldedBalance > Zatoshi(0) -> {
                    SpendableBalanceRowState(
                        title = stringRes(R.string.balances_pending),
                        icon = loadingImageRes(),
                        value = stringRes(balances.pendingShieldedBalance)
                    )
                }

                balances.totalShieldedBalance > balances.spendableShieldedBalance -> {
                    SpendableBalanceRowState(
                        title = stringRes(R.string.private_balance_unavailable_row),
                        icon = loadingImageRes(),
                        value =
                            stringRes(balances.totalShieldedBalance - balances.spendableShieldedBalance)
                    )
                }

                else -> {
                    null
                }
            },
        )
    }

    private fun onBack() = navigationRouter.back()
}
