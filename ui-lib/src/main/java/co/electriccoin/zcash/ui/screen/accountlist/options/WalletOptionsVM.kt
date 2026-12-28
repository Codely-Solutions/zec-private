package co.electriccoin.zcash.ui.screen.accountlist.options

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.HWWalletAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.accountlist.WalletsActionOwner
import co.electriccoin.zcash.ui.screen.accountlist.WalletsVisit
import co.electriccoin.zcash.ui.screen.accountlist.walletActionOwners
import co.electriccoin.zcash.ui.screen.disconnect.DisconnectArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    appAccess: AppAccessSession,
    walletAccess: WalletWriteAccess,
) : ViewModel() {
    private val isHidden = MutableStateFlow(false)
    private val accounts = getWalletAccounts.observe()
    private val resolved = getWalletAccounts.resolvedRows(args.accountKeyId)
        .stateIn(this, started = SharingStarted.Eagerly)
    private val visits = MutableStateFlow<WalletsVisit?>(null)
    private val owners = walletActionOwners(visits, appAccess, walletAccess)

    private var navigateJob: Job? = null

    init {
        viewModelScope.launch {
            combine(resolved, owners) { rows, owner ->
                owner?.takeIf { rows != null && rows.findAccount() == null }
            }.distinctUntilChanged().collect { owner ->
                if (owner != null) {
                    navigationRouter.navigateFromVisit(owner.entryId, owner::permits) {
                        NavigationCommand.Back.takeIf { resolved.value?.findAccount() == null }
                    }
                }
            }
        }
    }

    fun onVisit(entryId: String, visit: ScreenVisit?) {
        visits.value = visit?.let { WalletsVisit(entryId, it) }
    }

    val state: StateFlow<WalletOptionsState?> =
        combine(accounts, isHidden, owners) { rows, isHidden, owner ->
            val account = rows?.findAccount()
            if (account == null || isHidden) {
                null
            } else {
                WalletOptionsState.create(
                    isLedger = account is LedgerAccount,
                    onDisconnectClick = { owner?.let(::onDisconnectClick) },
                    onBack = { owner?.let(::onBack) },
                )
            }
        }.stateIn(this)

    private fun List<WalletAccount>.findAccount(): HWWalletAccount? =
        firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == args.accountKeyId } as? HWWalletAccount

    private fun onDisconnectClick(owner: WalletsActionOwner) {
        if (navigateJob?.isActive == true || !owner.permits() || accounts.value?.findAccount() == null) return
        navigateJob =
            viewModelScope.launch {
                isHidden.value = true
                var delivered = false
                try {
                    delay(350.milliseconds)
                    val canOpen = { owner.permits() && accounts.value?.findAccount() != null }
                    delivered = canOpen() && navigationRouter.deliverFromVisit(owner.entryId, canOpen) {
                        NavigationCommand.Replace(listOf(DisconnectArgs(accountKeyId = args.accountKeyId)))
                    }
                } finally {
                    if (!delivered) isHidden.value = false
                }
            }
    }

    private fun onBack(owner: WalletsActionOwner) {
        if (navigateJob?.isActive == true) return
        navigationRouter.navigateFromVisit(owner.entryId, owner::permits) { NavigationCommand.Back }
    }
}
