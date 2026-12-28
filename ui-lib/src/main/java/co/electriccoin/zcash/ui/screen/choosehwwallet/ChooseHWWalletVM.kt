package co.electriccoin.zcash.ui.screen.choosehwwallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connectkeystone.connect.ConnectKeystoneArgs
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class ChooseHWWalletVM(
    getWalletAccounts: GetWalletAccountsUseCase,
    private val navigationRouter: NavigationRouter,
    private val ledgerNavigator: LedgerNavigator,
) : ViewModel() {
    private val availableVendors = getWalletAccounts.membership()

    val state: StateFlow<ChooseHWWalletState> =
        availableVendors
            .map { createState(it) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(availableVendors.value)
            )

    private fun createState(available: AccountMembership?) =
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
                    ).takeIf { available?.canConnectKeystone == true },
                    HWWalletCardState(
                        image = imageRes(R.drawable.img_hw_wallet_ledger),
                        contentDescription = stringRes(R.string.accounts_ledger),
                        testTag = ChooseHWWalletTag.LEDGER_CARD,
                        onClick = ::onLedgerClick,
                    ).takeIf { available?.canConnectLedger == true },
                ),
            onBack = ::onBack,
        )

    private fun onKeystoneClick() {
        if (availableVendors.value?.canConnectKeystone == true) navigationRouter.forward(ConnectKeystoneArgs)
    }

    private fun onLedgerClick() {
        if (availableVendors.value?.canConnectLedger == true) ledgerNavigator.forwardToConnect()
    }

    private fun onBack() = navigationRouter.back()
}
