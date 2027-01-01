package co.electriccoin.zcash.ui.screen.tor.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateAndTorUseCase
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import co.electriccoin.zcash.ui.common.PreferenceChoiceSave

class TorSettingsVM(
    isTorEnabledUseCase: IsTorEnabledUseCase,
    private val navigationRouter: NavigationRouter,
    private val optInExchangeRateAndTor: OptInExchangeRateAndTorUseCase
) : ViewModel() {
    private val choice = PreferenceChoiceSave(viewModelScope, optInExchangeRateAndTor::invoke)

    val state =
        isTorEnabledUseCase
            .observePreference()
            .combine(choice.pending) { isEnabled, saving ->
                TorSettingsState(
                    isOptedIn = isEnabled,
                    onSaveClick = choice::save,
                    saving = saving,
                    onDismiss = ::onBack
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private fun onBack() {
        choice.cancel()
        navigationRouter.back()
    }
}
