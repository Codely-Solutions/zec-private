package co.electriccoin.zcash.ui.screen.migration.torfailure

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

class MigrationTorFailureVM(
    private val navigationRouter: NavigationRouter,
    private val args: MigrationTorFailureArgs,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    val state: StateFlow<MigrationTorFailureState?> =
        flowOf(
            MigrationTorFailureState(
                onReturnToProgress = ::onReturnToProgress,
                onBack = ::onBack,
            )
        ).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null,
        )

    private fun onReturnToProgress() {
        navigationRouter.stageResultFrom(sourceEntryId, { navigationRouter.isForegroundAtEntry(sourceEntryId) }) {
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(args.accountKeyId)))
        }
    }

    private fun onBack() {
        navigationRouter.stageResultFrom(sourceEntryId, { navigationRouter.isForegroundAtEntry(sourceEntryId) }) {
            NavigationCommand.Back
        }
    }
}
