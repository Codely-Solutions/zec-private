package co.electriccoin.zcash.ui.screen.receive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.receive.ReceiveReceiver
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToRequestZecUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.qrcode.ext.receiveAddress
import co.electriccoin.zcash.ui.screen.receive.info.ShieldedAddressInfoArgs
import co.electriccoin.zcash.ui.screen.receive.info.TransparentAddressInfoArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class ReceiveVM(
    observeSelectedWalletAccount: ObserveSelectedWalletAccountUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
    private val viewOnlyContent: ViewOnlyContent,
    private val observeAccountIcon: ObserveAccountIconUseCase,
    private val appAccessSession: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val expandedReceiver = MutableStateFlow(ReceiveReceiver.SHIELDED)
    private val selectedAccount = observeSelectedWalletAccount().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val loading = ReceiveState.Loading(::onBack)

    internal val state =
        combine(
            expandedReceiver,
            selectedAccount,
            observeAccountIcon.observeAll(),
            walletWriteAccess.version,
            appAccessSession.grant,
        ) { expanded, account, colors, token, grant ->
            if (account == null || !appAccessSession.permits(grant) || !walletWriteAccess.permits(token)) {
                return@combine loading
            }
            val isSoftware = account is ZodlAccount
            val (shieldedTitle, transparentTitle) = addressTitles(account)
            ReceiveState.Ready(
                addresses = ReceiveAddresses(account.unifiedAddress, account.transparentAddress, expanded),
                icon = if (isSoftware) {
                    imageRes(R.drawable.ic_zec_round_full)
                } else {
                    observeAccountIcon.iconOf(colors, account)
                },
                shieldedTitle = shieldedTitle,
                transparentTitle = transparentTitle,
                isSoftwareAccount = isSoftware,
                onBack = ::onBack,
                onAction = action@{ row, action ->
                    val current = selectedAccount.value ?: return@action
                    val receiver = row.receiver.toAndroidType()
                    if (!appAccessSession.permits(grant) || !walletWriteAccess.permits(token)) return@action
                    if (current.sdkAccount.accountUuid != account.sdkAccount.accountUuid ||
                        account.receiveAddress(receiver) != row.address ||
                        current.receiveAddress(receiver) != row.address
                    ) {
                        return@action
                    }
                    when (action) {
                        ReceiveAction.EXPAND -> expandedReceiver.value = row.receiver
                        ReceiveAction.HELP -> onAddressInfoClick(row.receiver)
                        ReceiveAction.COPY -> {
                            if (row.isShielded && navigationRouter.isForegroundAtEntry(sourceEntryId)) {
                                copyToClipboard(value = row.address)
                            }
                        }
                        ReceiveAction.QR -> navigationRouter.forward("${NavigationTargets.QR_CODE}/${receiver.ordinal}")
                        ReceiveAction.REQUEST -> navigateToRequestZec(receiver.ordinal)
                    }
                },
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = loading,
        )

    private fun onBack() = navigationRouter.back()

    private fun addressTitles(account: WalletAccount) =
        when (account) {
            is KeystoneAccount ->
                stringRes(R.string.accounts_keystone_shieldedAddress) to
                    stringRes(R.string.accounts_keystone_transparentAddress)
            is LedgerAccount ->
                stringRes(R.string.accounts_ledger_shieldedAddress) to
                    stringRes(R.string.accounts_ledger_transparentAddress)
            is ViewOnlyAccount -> viewOnlyContent.receiveShieldedTitle to viewOnlyContent.receiveTransparentTitle
            is ZodlAccount ->
                stringRes(R.string.accounts_zashi_shieldedAddress) to
                    stringRes(R.string.accounts_zashi_transparentAddress)
        }

    private fun onAddressInfoClick(receiver: ReceiveReceiver) {
        when (receiver) {
            ReceiveReceiver.SHIELDED -> navigationRouter.forward(ShieldedAddressInfoArgs)
            ReceiveReceiver.TRANSPARENT -> navigationRouter.forward(TransparentAddressInfoArgs)
        }
    }
}

private fun ReceiveReceiver.toAndroidType(): ReceiveAddressType =
    when (this) {
        ReceiveReceiver.SHIELDED -> ReceiveAddressType.Unified
        ReceiveReceiver.TRANSPARENT -> ReceiveAddressType.Transparent
    }
