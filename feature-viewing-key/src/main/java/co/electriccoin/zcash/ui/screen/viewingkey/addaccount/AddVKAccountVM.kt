package co.electriccoin.zcash.ui.screen.viewingkey.addaccount

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.canConnectHardwareWallet
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsState
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletArgs
import co.electriccoin.zcash.ui.screen.viewingkey.importvk.ImportVKArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Offers the ways to add an account. Connecting a hardware wallet is offered while the wallet holds
 * no account of some vendor, the same rule the vendor picker lists the vendors by. Picking an option
 * first hides the sheet and only then replaces it with the chosen flow, so the sheet animates away
 * instead of vanishing under the next screen and leaves no hidden destination behind on the back
 * stack.
 */
internal class AddVKAccountVM(
    getWalletAccounts: GetWalletAccountsUseCase,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val isHidden = MutableStateFlow(false)

    private var navigateJob: Job? = null

    private val accounts = getWalletAccounts.observe()

    val state: StateFlow<WalletOptionsState?> =
        combine(accounts, isHidden) { rows, hidden ->
            if (hidden) null else createState(loaded = rows != null, canConnect = rows.canConnectHardwareWallet())
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue =
                createState(loaded = accounts.value != null, canConnect = accounts.value.canConnectHardwareWallet()),
        )

    private fun createState(loaded: Boolean, canConnect: Boolean) =
        WalletOptionsState.addAccount(
            canConnectHardwareWallet = canConnect,
            onConnectHardwareWalletClick = {
                hideThenReplaceWith(ChooseHWWalletArgs) { accounts.value?.canConnectHardwareWallet() == true }
            },
            onImportClick = { hideThenReplaceWith(ImportVKArgs) { accounts.value != null } },
            onBack = ::onBack,
            isLoading = !loaded,
        )

    private fun hideThenReplaceWith(route: Any, eligible: () -> Boolean) {
        if (navigateJob?.isActive == true || !navigationRouter.isForegroundAtEntry(sourceEntryId) || !eligible()) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        navigateJob =
            viewModelScope.launch {
                isHidden.value = true
                delay(350.milliseconds)
                val canOpen = { navigationRouter.isAtActivation(origin, continuousForeground = true) && eligible() }
                val delivered = canOpen() && navigationRouter.commitFrom(sourceEntryId, canOpen) {
                    NavigationCommand.Replace(listOf(route))
                }
                if (!delivered) isHidden.value = false
            }
    }

    private fun onBack() {
        if (navigateJob?.isActive == true) return
        navigationRouter.backFrom(sourceEntryId)
    }
}
