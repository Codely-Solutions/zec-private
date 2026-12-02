package co.electriccoin.zcash.ui.screen.error

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.whileAtEntry
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.engineForError
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerArgs
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

class SyncErrorVM(
    private val args: ErrorArgs.SyncError,
    private val navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
    private val synchronizerProvider: SynchronizerProvider,
    isTorEnabledUseCase: IsTorEnabledUseCase,
    private val errorOwner: NavigateToErrorUseCase,
    reportAccess: WalletReportAccess,
    private val transportAccess: WalletTransportAccess,
    private val route: ErrorRoute? = null,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val reportPermission = reportAccess.bind(viewModelScope)
    private val recoveryPermission = reportAccess.captureWallet()
    private val recoveryEngine = route?.let { synchronizerProvider.engineForError(args.synchronizerError) }
    private val retryPending = MutableStateFlow(false)

    override fun onCleared() {
        route?.let(errorOwner::clear)
        super.onCleared()
    }

    val state: StateFlow<SyncErrorState> =
        combine(isTorEnabledUseCase.observe().take(1).onStart { emit(false) }, retryPending) { tor, pending ->
            createState(tor == true, pending)
        }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(isTorEnabled = false, pending = false)
            )

    private fun onBack() = navigationRouter.backFrom(sourceEntryId)

    private fun createState(isTorEnabled: Boolean, pending: Boolean) =
        SyncErrorState(
            tryAgain =
                ButtonState(
                    text = stringRes(
                        if (pending) co.electriccoin.zcash.ui.design.R.string.general_loading
                        else co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain
                    ),
                    icon = R.drawable.ic_sync_error_try_again,
                    trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                    isEnabled = recoveryEngine != null && !pending,
                    onClick = ::onTryAgainClick
                ),
            switchServer =
                ButtonState(
                    text = stringRes(R.string.sync_error_switch_server),
                    icon = R.drawable.ic_sync_error_switch_server,
                    trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                    onClick = ::onSwitchServerClick
                ),
            disableTor =
                if (isTorEnabled) {
                    ButtonState(
                        text = stringRes(R.string.sync_error_disable_tor),
                        icon = R.drawable.ic_sync_error_disable_tor,
                        trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                        onClick = ::onDisableTorClick
                    )
                } else {
                    null
                },
            support =
                ButtonState(
                    text = stringRes(R.string.sync_error_contact_support),
                    onClick = ::sendReportClick
                ),
            onBack = ::onBack
        )

    private fun onTryAgainClick() {
        val engine = recoveryEngine ?: return
        val origin = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId && it.hostResumed } ?: return
        val ownsVisit = {
            recoveryPermission() && route?.let(errorOwner::argsFor) === args &&
                navigationRouter.isAtActivation(origin, continuousForeground = true)
        }
        if (ownsVisit() && retryPending.compareAndSet(false, true)) {
            viewModelScope.launch {
                try {
                    if (retryOriginalEngine(engine, ownsVisit) && ownsVisit()) onBack()
                } finally {
                    retryPending.value = false
                }
            }
        }
    }

    private suspend fun retryOriginalEngine(engine: Synchronizer, ownsVisit: () -> Boolean): Boolean {
        var restarted = false
        navigationRouter.whileAtEntry(sourceEntryId, requireForeground = true) {
            transportAccess.switchWhenIdle {
                currentCoroutineContext().ensureActive()
                val current = synchronizerProvider.engineForError(args.synchronizerError)
                if (ownsVisit() && current === engine && !transportAccess.isRetired(engine)) {
                    transportAccess.retire(engine)
                    synchronizerProvider.resetSynchronizer()
                    restarted = true
                }
            }
        }
        return restarted
    }

    private fun onSwitchServerClick() = navigationRouter.forward(ChooseServerArgs)

    private fun onDisableTorClick() = navigationRouter.forward(TorSettingsArgs)

    private fun sendReportClick() {
        if (!navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val allowed = reportPermission()
        if (!allowed()) return
        viewModelScope.launch {
            if (sendEmailUseCase(args.synchronizerError, allowed) && allowed()) onBack()
        }
    }
}
