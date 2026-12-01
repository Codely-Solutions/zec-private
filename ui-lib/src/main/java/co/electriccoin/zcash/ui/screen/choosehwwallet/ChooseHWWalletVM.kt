package co.electriccoin.zcash.ui.screen.choosehwwallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.canConnectKeystone
import co.electriccoin.zcash.ui.common.model.canConnectLedger
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.screen.connectkeystone.connect.ConnectKeystoneArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChooseHWWalletVM(
    getWalletAccounts: GetWalletAccountsUseCase,
    private val navigationRouter: NavigationRouter,
    private val ledgerNavigator: LedgerNavigator,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val accounts = getWalletAccounts.observe()
    private var connectJob: Job? = null

    val state: StateFlow<ChooseHWWalletState> =
        accounts
            .map { createState(it) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = createState(accounts.value)
            )

    private fun createState(accounts: List<WalletAccount>?) =
        ChooseHWWalletState(
            title = stringRes(R.string.chooseHWWallet_title),
            subtitle = stringRes(R.string.chooseHWWallet_subtitle),
            cards =
                listOfNotNull(
                    HWWalletCardState(
                        image = imageRes(R.drawable.img_hw_wallet_keystone),
                        contentDescription = stringRes(R.string.accounts_keystone),
                        testTag = ChooseHWWalletTag.KEYSTONE_CARD,
                        onClick = ::onKeystoneClick,
                    ).takeIf { accounts != null && accounts.canConnectKeystone() },
                    HWWalletCardState(
                        image = imageRes(R.drawable.img_hw_wallet_ledger),
                        contentDescription = stringRes(R.string.accounts_ledger),
                        testTag = ChooseHWWalletTag.LEDGER_CARD,
                        onClick = ::onLedgerClick,
                    ).takeIf { accounts != null && accounts.canConnectLedger() },
                ),
            onBack = ::onBack,
            isLoading = accounts == null,
        )

    private fun onKeystoneClick() = connect({ it.canConnectKeystone() }) { canOpen ->
        navigationRouter.commitFrom(sourceEntryId, canOpen) {
            NavigationCommand.Forward(listOf(ConnectKeystoneArgs))
        }
    }

    private fun onLedgerClick() = connect({ it.canConnectLedger() }) { canOpen ->
        ledgerNavigator.forwardToConnect(sourceEntryId, canOpen)
    }

    private fun connect(
        eligible: (List<WalletAccount>) -> Boolean,
        open: suspend (() -> Boolean) -> Unit,
    ) {
        if (connectJob?.isActive == true || !navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        val canOpen = {
            navigationRouter.isAtActivation(origin, continuousForeground = true) &&
                accounts.value?.let(eligible) == true
        }
        if (canOpen()) connectJob = viewModelScope.launch { open(canOpen) }
    }

    private fun onBack() = navigationRouter.backFrom(sourceEntryId)
}
