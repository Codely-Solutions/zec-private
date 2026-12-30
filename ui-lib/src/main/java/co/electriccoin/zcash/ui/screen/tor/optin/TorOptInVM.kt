package co.electriccoin.zcash.ui.screen.tor.optin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateAndTorUseCase
import co.electriccoin.zcash.ui.common.PreferenceChoiceSave
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class TorOptInVM(
    private val optInExchangeRateAndTor: OptInExchangeRateAndTorUseCase,
    private val navigationRouter: NavigationRouter
) : ViewModel() {
    private val choice = PreferenceChoiceSave(viewModelScope, optInExchangeRateAndTor::invoke)
    private val ready = TorOptInState(
        onBack = {
            choice.cancel()
            navigationRouter.back()
        },
        onEnableClick = { choice.save(true) },
        onSkipClick = { choice.save(false) },
    )
    val state = choice.pending.map { ready.copy(saving = it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ready)
}
