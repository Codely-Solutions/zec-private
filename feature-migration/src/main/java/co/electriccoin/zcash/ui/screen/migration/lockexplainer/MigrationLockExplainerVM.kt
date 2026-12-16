package co.electriccoin.zcash.ui.screen.migration.lockexplainer

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Retained for a restored navigation stack. Both actions dismiss the explanation.
class MigrationLockExplainerVM(
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    val state: StateFlow<MigrationLockExplainerState?> =
        MutableStateFlow(
            MigrationLockExplainerState(
                onGotIt = ::onBack,
                onBack = ::onBack,
            )
        ).asStateFlow()

    private fun onBack() = navigationRouter.back()
}
