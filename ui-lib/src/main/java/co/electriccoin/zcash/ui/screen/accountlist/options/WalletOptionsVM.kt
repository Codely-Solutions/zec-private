package co.electriccoin.zcash.ui.screen.accountlist.options

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.HWWalletAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.screen.disconnect.DisconnectArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Offers the options of one hardware wallet. Choosing to disconnect first hides the sheet and only
 * then replaces it with the disconnect screen for that account, so the sheet animates away and
 * leaves no hidden destination on the back stack; back from the disconnect screen returns to the
 * Wallets & Hardware screen.
 */
internal class WalletOptionsVM(
    private val args: WalletOptionsArgs,
    getWalletAccounts: GetWalletAccountsUseCase,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val isHidden = MutableStateFlow(false)
    private val accounts = getWalletAccounts.observe()

    private var navigateJob: Job? = null

    init {
        viewModelScope.launch {
            accounts.filterNotNull().first { it.findAccount() == null }
            navigationRouter.stageResultFrom(sourceEntryId, ::accountIsGone) { NavigationCommand.Back }
        }
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    val state: StateFlow<WalletOptionsState?> =
        combine(accounts, isHidden, ::createState).stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = createState(accounts.value, hidden = false),
        )

    private fun createState(rows: List<WalletAccount>?, hidden: Boolean): WalletOptionsState? {
        val account = rows?.findAccount()
        return if (hidden || rows != null && account == null) {
            null
        } else {
            WalletOptionsState.create(
                isLedger = account is LedgerAccount,
                onDisconnectClick = ::onDisconnectClick,
                onBack = ::onBack,
                isLoading = rows == null,
            )
        }
    }

    private fun List<WalletAccount>.findAccount(): HWWalletAccount? =
        firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == args.accountKeyId } as? HWWalletAccount

    private fun accountIsGone(): Boolean =
        accounts.value?.let { it.findAccount() == null } == true

    private fun onDisconnectClick() {
        if (navigateJob?.isActive == true || !navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        if (accounts.value?.findAccount() == null) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        navigateJob =
            viewModelScope.launch {
                isHidden.update { true }
                delay(350.milliseconds)
                val canOpen = {
                    navigationRouter.isAtActivation(origin, continuousForeground = true) &&
                        accounts.value?.findAccount() != null
                }
                val delivered = canOpen() && navigationRouter.commitFrom(sourceEntryId, canOpen) {
                    NavigationCommand.Replace(listOf(DisconnectArgs(accountKeyId = args.accountKeyId)))
                }
                if (!delivered) isHidden.value = false
            }
    }

    private fun onBack() {
        if (navigateJob?.isActive == true) return
        navigationRouter.backFrom(sourceEntryId)
    }
}
