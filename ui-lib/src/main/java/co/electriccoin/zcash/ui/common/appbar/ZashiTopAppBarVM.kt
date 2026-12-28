package co.electriccoin.zcash.ui.common.appbar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import kotlin.time.Duration
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ZashiTopAppBarVM(
    getWalletAccountsUseCase: GetWalletAccountsUseCase,
    private val standardPreferenceProvider: StandardPreferenceProvider,
    private val navigationRouter: NavigationRouter,
    private val viewOnlyContent: ViewOnlyContent,
    private val observeAccountIcon: ObserveAccountIconUseCase,
) : ViewModel() {
    private val isHideBalances: StateFlow<Boolean?> = booleanStateFlow(StandardPreferenceKeys.IS_HIDE_BALANCES)

    val state =
        combine(
            getWalletAccountsUseCase.observe(),
            isHideBalances,
            observeAccountIcon.observeAll(),
        ) { accounts, isHideBalances, colors ->
            createState(accounts, isHideBalances, colors)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, replayExpiration = Duration.ZERO),
            initialValue =
                createState(
                    accounts = getWalletAccountsUseCase.observe().value,
                    isHideBalances = isHideBalances.value,
                    colors = emptyMap()
                )
        )

    private fun createState(
        accounts: List<WalletAccount>?,
        isHideBalances: Boolean?,
        colors: Map<AccountUuid, Color>,
    ): ZashiMainTopAppBarState {
        val current = accounts?.firstOrNull { it.isSelected }
        return ZashiMainTopAppBarState(
            accountSwitchState =
                current?.let { account ->
                    AccountSwitchState(
                        icon = observeAccountIcon.iconOf(colors, account),
                        name = account.name,
                        subtitle = subtitleOf(account),
                        onAccountTypeClick = ::onAccountTypeClicked,
                    )
                } ?: accounts?.takeIf { it.isNotEmpty() }?.let {
                    AccountSwitchState(
                        icon = null,
                        name = stringRes(R.string.accounts_addressBook_your),
                        subtitle = null,
                        onAccountTypeClick = ::onAccountTypeClicked,
                    )
                },
            balanceVisibilityButton = balanceButton(isHideBalances),
            moreButton =
                IconButtonState(
                    icon = co.electriccoin.zcash.ui.R.drawable.ic_home_more,
                    onClick = { navigationRouter.forward(MoreArgs) },
                    contentDescription = stringRes(R.string.general_more)
                )
        )
    }

    private fun subtitleOf(account: WalletAccount): StringResource? =
        when (account) {
            is KeystoneAccount,
            is LedgerAccount,
            is ZodlAccount -> null

            is ViewOnlyAccount -> viewOnlyContent.topBarSubtitle
        }

    private fun onAccountTypeClicked() = navigationRouter.forward(AccountListArgs)

    private fun balanceButton(hidden: Boolean?) =
        balanceVisibilityButton(hidden) { hide ->
            if (hidden == isHideBalances.value) {
                viewModelScope.launch {
                    StandardPreferenceKeys.IS_HIDE_BALANCES.putValue(standardPreferenceProvider(), hide)
                }
            }
        }

    private fun booleanStateFlow(default: BooleanPreferenceDefault): StateFlow<Boolean?> =
        flow<Boolean?> {
            emitAll(default.observe(standardPreferenceProvider()))
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, replayExpiration = Duration.ZERO),
            null
        )
}

internal fun balanceVisibilityButton(
    hidden: Boolean?,
    setHidden: (Boolean) -> Unit
): IconButtonState =
    IconButtonState(
        icon =
            if (hidden == true) {
                R.drawable.ic_app_bar_balances_hide
            } else {
                R.drawable.ic_app_bar_balances_show
            },
        isEnabled = hidden != null,
        contentDescription =
            when (hidden) {
                true -> stringRes(R.string.show_balances_content_description)
                false -> stringRes(R.string.hide_balances_content_description)
                null -> stringRes(R.string.balance_visibility_loading)
            },
        hapticFeedbackType = if (hidden == true) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
        onClick = { if (hidden != null) setHidden(!hidden) }
    )
