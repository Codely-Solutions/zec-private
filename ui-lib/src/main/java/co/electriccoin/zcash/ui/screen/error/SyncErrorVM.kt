package co.electriccoin.zcash.ui.screen.error

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerArgs
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class SyncErrorVM(
    private val args: ErrorArgs.SyncError,
    private val navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
    private val synchronizerProvider: SynchronizerProvider,
    private val entryId: String,
    private val isTorEnabledUseCase: IsTorEnabledUseCase
) : ViewModel() {
    private val displayed = MutableStateFlow(createState(null, false))
    val state = displayed.asStateFlow()
    private var report: Job? = null
    private var settings: Job? = null
    private var visit: Any? = null

    fun beginVisit() {
        endVisit()
        val owner = Any()
        visit = owner
        displayed.value = createState(owner, false)
        settings = viewModelScope.launch {
            isTorEnabledUseCase.observe()
                .catch { if (it is Error || it is CancellationException) throw it else emit(false) }
                .collect { if (visit === owner) displayed.value = createState(owner, it) }
        }
    }

    fun endVisit() {
        visit = null
        settings?.cancel()
        report?.cancel()
    }

    private fun createState(owner: Any?, isTorEnabled: Boolean) =
        SyncErrorState.create(
            retry = {
                leave(owner) {
                    synchronizerProvider.resetSynchronizer()
                    NavigationCommand.Back
                }
            },
            server = { leave(owner) { NavigationCommand.Forward(listOf(ChooseServerArgs)) } },
            tor = if (isTorEnabled) {
                { leave(owner) { NavigationCommand.Forward(listOf(TorSettingsArgs)) } }
            } else null,
            support = { if (owner != null && visit === owner) sendReportClick(owner) },
            back = { leave(owner) { NavigationCommand.Back } },
        )

    private fun leave(owner: Any?, action: () -> NavigationCommand) {
        if (owner == null || visit !== owner) return
        report?.cancel()
        navigationRouter.navigateFromVisit(entryId, { visit === owner }) {
            endVisit()
            action()
        }
    }

    private fun sendReportClick(owner: Any) {
        if (report?.isActive == true) return
        val current = { visit === owner }
        report = viewModelScope.launch {
            val handedOff = runCatching { sendEmailUseCase(args.synchronizerError, current) }
                .getOrElse { if (it is CancellationException) throw it else false }
            if (handedOff) {
                leave(owner) { NavigationCommand.Back }
            }
        }
    }
}
