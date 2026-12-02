package co.electriccoin.zcash.ui.screen.home.shieldfunds

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.provider.recoverableReads
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.TickerLocation.HIDDEN
import co.electriccoin.zcash.ui.design.util.asPrivacySensitive
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ShieldFundsInfoVM(
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val shieldFundsInfoProvider: ShieldFundsInfoProvider,
    private val navigationRouter: NavigationRouter,
    private val shieldFunds: ShieldFundsUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    private val preference =
        shieldFundsInfoProvider.observe().recoverableReads().map { it.getOrNull() }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(0, 0),
            initialValue = null,
        )

    val state: StateFlow<ShieldFundsInfoState?> =
        combine(
            getSelectedWalletAccount.observe(),
            preference,
        ) { account, infoEnabled ->
            val confirm = account?.takeIf { it.isSpendable && it.isShieldingAvailable == true }?.let {
                shieldFunds.confirm(it, closeCurrentScreen = true, sourceEntryId)
            }
            ShieldFundsInfoState(
                onBack = ::onBack,
                primaryButton =
                    ButtonState(
                        onClick = confirm ?: {},
                        isEnabled = confirm != null,
                        text = stringRes(R.string.smartBanner_content_shield_button),
                        hapticFeedbackType = HapticFeedbackType.Confirm
                    ),
                secondaryButton =
                    ButtonState(
                        onClick = ::onNotNowClick,
                        text = stringRes(R.string.smartBanner_help_shield_notNow),
                    ),
                subtitle =
                    account?.transparentBalance?.let { amount ->
                        stringRes(
                            R.string.home_message_transparent_balance_subtitle,
                            stringRes(amount, HIDDEN).asPrivacySensitive(),
                            CURRENCY_TICKER
                        )
                    } ?: stringRes(R.string.shield_balance_unavailable),
                checkbox = infoEnabled?.let {
                    CheckboxState(
                        title = stringRes(R.string.smartBanner_help_shield_doNotShowAgain),
                        onClick = ::onCheckboxClick,
                        isChecked = !it
                    )
                }
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    @Suppress("TooGenericExceptionCaught") // Keep the last saved checkbox state after a failed write.
    private fun onCheckboxClick() = viewModelScope.launch {
        try {
            shieldFundsInfoProvider.flip()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Twig.warn { "Shielding explainer preference could not be saved (${e.javaClass.simpleName})." }
        }
    }

    private fun onNotNowClick() = navigationRouter.back()

    private fun onBack() = navigationRouter.back()
}
