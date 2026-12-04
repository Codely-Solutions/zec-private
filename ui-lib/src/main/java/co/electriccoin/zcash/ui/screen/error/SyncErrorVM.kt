package co.electriccoin.zcash.ui.screen.error

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.forwardFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.whileAtEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.EngineFailure
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerArgs
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
    private var reportDismissed = false
    private val reportPermission = reportAccess.bind(viewModelScope) { !reportDismissed }
    private val recoveryWallet = reportAccess.captureWalletOwner()
    private val recoveryEngine = route?.let { args.synchronizerError.origin?.get() }
    private val retryPending = MutableStateFlow(false)
    private val recoveryAvailable = recoveryEngine?.let { origin ->
        synchronizerProvider.engineFailureChanges.map { matchesRecovery(origin, it) }
    } ?: flowOf(false)

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        route?.let(errorOwner::clear)
        super.onCleared()
    }

    val state: StateFlow<SyncErrorState> =
        combine(
            isTorEnabledUseCase.observe().take(1).onStart { emit(false) },
            retryPending,
            recoveryAvailable,
        ) { tor, pending, canRetry ->
            createState(tor == true, pending, canRetry)
        }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(isTorEnabled = false, pending = false, canRetry = false)
            )

    private fun onBack() {
        if (reportDismissed) return
        reportDismissed = true
        navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Back }
    }

    private fun createState(isTorEnabled: Boolean, pending: Boolean, canRetry: Boolean) =
        SyncErrorState(
            tryAgain =
                ButtonState(
                    text = stringRes(
                        if (pending) co.electriccoin.zcash.ui.design.R.string.general_loading
                        else co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain
                    ),
                    icon = R.drawable.ic_sync_error_try_again,
                    trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                    isEnabled = canRetry && !pending,
                    onClick = {}
                ),
            switchServer =
                ButtonState(
                    text = stringRes(R.string.sync_error_switch_server),
                    icon = R.drawable.ic_sync_error_switch_server,
                    trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                    onClick = { openTrafficSettings(ChooseServerArgs) }
                ),
            disableTor =
                if (isTorEnabled) {
                    ButtonState(
                        text = stringRes(R.string.sync_error_disable_tor),
                        icon = R.drawable.ic_sync_error_disable_tor,
                        trailingIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_right,
                        onClick = { openTrafficSettings(TorSettingsArgs) }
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

    internal fun bindRetry(
        state: SyncErrorState,
        access: AppAccessSession,
        grant: AppAccessSession.Grant?,
    ): SyncErrorState {
        val mayRecover = { access.permits(grant) && recoveryWallet() }
        return state.copy(tryAgain = state.tryAgain.copy(
            isEnabled = state.tryAgain.isEnabled && mayRecover(),
            onClick = { onTryAgainClick(mayRecover) },
        ))
    }

    private fun onTryAgainClick(mayRecover: () -> Boolean) {
        val engine = recoveryEngine ?: return
        val origin = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId && it.hostResumed } ?: return
        val ownsVisit = {
            !reportDismissed && mayRecover() && route?.let(errorOwner::argsFor) === args &&
                navigationRouter.isAtActivation(origin, continuousForeground = true)
        }
        if (ownsVisit() && matchesRecovery(engine, synchronizerProvider.currentEngineFailure) &&
            retryPending.compareAndSet(false, true)
        ) {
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
            coroutineScope {
                var waitingForTransport = true
                val attempt = launch(start = CoroutineStart.LAZY) {
                    transportAccess.switchWhenIdle {
                        waitingForTransport = false
                        currentCoroutineContext().ensureActive()
                        val latest = synchronizerProvider.currentEngineFailure
                            ?.takeIf { matchesRecovery(engine, it) }
                        if (latest != null && ownsVisit() && !transportAccess.isRetired(engine)) {
                            restarted = synchronizerProvider.resetSynchronizerForFailure(latest)
                        }
                    }
                }
                val observation = launch {
                    synchronizerProvider.engineFailureChanges.first { !matchesRecovery(engine, it) }
                    if (waitingForTransport) attempt.cancel()
                }
                try {
                    attempt.join()
                } finally {
                    observation.cancel()
                }
            }
        }
        return restarted
    }

    private fun matchesRecovery(engine: Synchronizer, failure: EngineFailure?): Boolean =
        failure != null && failure.engine === engine && failure.episode === args.failureEpisode &&
            errorOwner.isSyncError(failure.failure)

    private fun openTrafficSettings(destination: Any) =
        navigationRouter.forwardFrom(sourceEntryId, {
            !reportDismissed && navigationRouter.isForegroundAtEntry(sourceEntryId)
        }) {
            destination
        }

    private fun sendReportClick() {
        if (!navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val allowed = reportPermission()
        if (!allowed()) return
        viewModelScope.launch {
            if (sendEmailUseCase(args.synchronizerError, allowed) && allowed()) onBack()
        }
    }
}
