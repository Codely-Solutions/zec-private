package co.electriccoin.zcash.ui.screen.selectkeystoneaccount.viewmodel

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.DeriveKeystoneAccountUnifiedAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.PendingKeystoneAccounts
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.checkbox.ZashiExpandedCheckboxListItemState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.SelectKeystoneAccount
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.model.SelectKeystoneAccountState
import com.keystone.module.ZcashAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SelectKeystoneAccountViewModel(
    private val args: SelectKeystoneAccount,
    private val pending: PendingKeystoneAccounts,
    private val deriveKeystoneAccountUnifiedAddress: DeriveKeystoneAccountUnifiedAddressUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    private val account = pending.get(args.scanId)?.accounts?.firstOrNull()

    private val selectedAccount = MutableStateFlow(account)
    private val derivedAddress = MutableStateFlow<String?>(null)

    init {
        if (account == null) navigationRouter.backToRoot() else deriveAddress(account)
    }

    override fun onCleared() {
        pending.clear(args.scanId)
        super.onCleared()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun deriveAddress(account: ZcashAccount) =
        viewModelScope.launch {
            try {
                derivedAddress.value = deriveKeystoneAccountUnifiedAddress(account)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                // Deriving the unified address fails when the scanned UFVK doesn't belong to this
                // app's network (e.g. a mainnet Keystone account scanned into a testnet build) —
                // surface the dedicated error sheet instead of letting the exception kill the app.
                if (pending.get(args.scanId) != null) {
                    navigateToError(ErrorArgs.KeystoneAccountUnsupported(e)) { replace(it) }
                }
            }
        }

    val state =
        combine(selectedAccount, derivedAddress) { selection, address -> createState(selection, address) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private fun createState(
        selection: ZcashAccount?,
        address: String?
    ): SelectKeystoneAccountState =
        SelectKeystoneAccountState(
            onBackClick = ::onBackClick,
            title = stringRes(co.electriccoin.zcash.ui.R.string.keystone_addHWWallet_title),
            subtitle = stringRes(co.electriccoin.zcash.ui.R.string.keystone_addHWWallet_desc),
            items =
                listOfNotNull(
                    if (account != null && address != null) {
                        createCheckboxState(account, address, selection)
                    } else {
                        null
                    }
                ),
            positiveButtonState =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.R.string.select_keystone_account_positive),
                    onClick = { if (selection != null && address != null) onConfirmClick() },
                    isEnabled = selection != null && address != null,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                )
        )

    private fun createCheckboxState(
        account: ZcashAccount,
        address: String,
        selection: ZcashAccount?
    ) = ZashiExpandedCheckboxListItemState(
        title =
            account.name
                ?.takeIf { it.isNotBlank() }
                ?.let { stringRes(it) }
                ?: stringRes(co.electriccoin.zcash.ui.R.string.keystone_wallet),
        subtitle = stringResByAddress(address),
        icon = R.drawable.ic_item_keystone,
        isSelected = selection == account,
        onClick = { onSelectAccountClick(account) },
        info = null
    )

    private fun onSelectAccountClick(account: ZcashAccount) {
        selectedAccount.update {
            if (it == account) {
                null
            } else {
                account
            }
        }
    }

    private fun onBackClick() = navigationRouter.backToRoot()

    private fun onConfirmClick() {
        if (pending.get(args.scanId) == null || selectedAccount.value == null || derivedAddress.value == null) return
        navigationRouter.forward(HWNewOrActiveArgs(HWWalletEnrollment.Keystone(args.scanId)))
    }
}
