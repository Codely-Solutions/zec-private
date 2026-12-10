package co.electriccoin.zcash.ui.screen.receive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.receive.ReceiveReceiver
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.forwardFrom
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    private val visits = if (sourceEntryId == null) flowOf(null) else navigationRouter.activeEntry
    private val actionOwners = combine(walletWriteAccess.version, appAccessSession.grant, visits, ::Triple)

    internal val state =
        combine(
            expandedReceiver,
            selectedAccount,
            observeAccountIcon.observeAll(),
            actionOwners,
        ) { expanded, account, colors, (token, grant, origin) ->
            val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId, origin)
            if (account == null || !appAccessSession.permits(grant) || !walletWriteAccess.permits(token)) {
                return@combine loading(ownsVisit)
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
                onBack = { ownsVisit?.let(::onBack) },
                onAction = action@{ row, action ->
                    val receiver = row.receiver.toAndroidType()
                    if (account.receiveAddress(receiver) != row.address) return@action
                    val permits = {
                        val current = selectedAccount.value
                        val sameReceiver = current != null &&
                            current.sdkAccount.accountUuid == account.sdkAccount.accountUuid &&
                            current.receiveAddress(receiver) == row.address
                        sameReceiver && ownsVisit?.invoke() == true &&
                            appAccessSession.permits(grant) && walletWriteAccess.permits(token)
                    }
                    if (!permits()) return@action
                    when (action) {
                        ReceiveAction.EXPAND -> expandedReceiver.value = row.receiver
                        ReceiveAction.HELP -> onAddressInfoClick(row.receiver, permits)
                        ReceiveAction.COPY -> if (row.isShielded) copyToClipboard(value = row.address)
                        ReceiveAction.QR -> navigationRouter.forwardFrom(sourceEntryId, permits) {
                            "${NavigationTargets.QR_CODE}/${receiver.ordinal}"
                        }
                        ReceiveAction.REQUEST -> onRequest(receiver, permits)
                    }
                },
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = loading(navigationRouter.captureForegroundAction(sourceEntryId)),
        )

    private fun loading(ownsVisit: (() -> Boolean)?) = ReceiveState.Loading { ownsVisit?.let(::onBack) }

    private fun onBack(ownsVisit: () -> Boolean) {
        if (!ownsVisit()) return
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back }
        }
    }

    private fun onRequest(receiver: ReceiveAddressType, permits: () -> Boolean) {
        if (sourceEntryId == null) {
            navigateToRequestZec(receiver.ordinal)
        } else {
            viewModelScope.launch { navigateToRequestZec.openFrom(sourceEntryId, receiver.ordinal, permits) }
        }
    }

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

    private fun onAddressInfoClick(receiver: ReceiveReceiver, permits: () -> Boolean) {
        navigationRouter.forwardFrom(sourceEntryId, permits) {
            when (receiver) {
                ReceiveReceiver.SHIELDED -> ShieldedAddressInfoArgs
                ReceiveReceiver.TRANSPARENT -> TransparentAddressInfoArgs
            }
        }
    }
}

private fun ReceiveReceiver.toAndroidType(): ReceiveAddressType =
    when (this) {
        ReceiveReceiver.SHIELDED -> ReceiveAddressType.Unified
        ReceiveReceiver.TRANSPARENT -> ReceiveAddressType.Transparent
    }
