package co.electriccoin.zcash.ui.screen.home.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.forwardFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.NavigateToWalletBackupUseCase
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class WalletBackupDetailViewModel(
    private val args: WalletBackupDetail,
    private val navigationRouter: NavigationRouter,
    private val navigateToWalletBackup: NavigateToWalletBackupUseCase,
    private val appAccessSession: AppAccessSession,
    private val sourceEntryId: String,
) : ViewModel() {
    private var backingOut = false

    init {
        addCloseable(AutoCloseable { navigationRouter.discardResultFrom(sourceEntryId) })
    }

    val state =
        MutableStateFlow(
            WalletBackupDetailState(
                onBack = ::onBack,
                onNextClick = ::onNextClick,
                onInfoClick = ::onInfoClick
            )
        ).asStateFlow()

    private fun onNextClick() {
        if (backingOut) return
        val canOpen = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccessSession) ?: return
        navigateToWalletBackup(true, sourceEntryId) { canOpen() && !backingOut }
    }

    private fun onInfoClick() {
        if (backingOut) return
        val canOpen = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccessSession) ?: return
        navigationRouter.forwardFrom(sourceEntryId, { canOpen() && !backingOut }) { SeedInfo }
    }

    private fun onBack() {
        if (backingOut) return
        backingOut = true
        navigationRouter.discardResultFrom(sourceEntryId)
        viewModelScope.launch {
            val committed = navigationRouter.commitFrom(sourceEntryId) {
                if (args.isOpenedFromSeedBackupInfo) NavigationCommand.Replace(listOf(SeedBackupInfo))
                else NavigationCommand.Back
            }
            if (!committed) backingOut = false
        }
    }
}
