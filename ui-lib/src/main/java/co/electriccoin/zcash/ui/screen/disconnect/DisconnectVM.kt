package co.electriccoin.zcash.ui.screen.disconnect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.component.WalletConfirmation
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.HWWalletAccount
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.DisconnectUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/**
 * Disconnects the hardware wallet account [DisconnectArgs.accountKeyId] names, or the selected
 * account when it names none. Opening it for anything but a hardware wallet account goes back.
 * A disconnect started from the Wallets & Hardware screen (a named account) returns to that list,
 * as removing a view-only account does; one started from the advanced settings returns to the root.
 */
class DisconnectVM(
    args: DisconnectArgs,
    observeSelectedWalletAccount: ObserveSelectedWalletAccountUseCase,
    getWalletAccounts: GetWalletAccountsUseCase,
    private val disconnect: DisconnectUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val confirmation = WalletConfirmation(appAccess)
    private val disconnectLce = mutableLce<Unit>().also { it.retireErrorsWhen(appAccess.grantChanges()) }

    private val accountKeyId = args.accountKeyId

    init {
        addCloseable(AutoCloseable { navigationRouter.discardResultFrom(sourceEntryId) })
        viewModelScope.launch {
            val account =
                if (accountKeyId == null) {
                    observeSelectedWalletAccount.require().first()
                } else {
                    getWalletAccounts.require().first().findByKeyId(accountKeyId)
                }
            if (account !is HWWalletAccount) {
                navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Back }
            }
        }
    }

    /**
     * Skips non-hardware and missing accounts instead of mapping them to null, so the screen keeps
     * showing the disconnected account while it is deleted, the selection moves to the software
     * wallet and the navigation unwinds it.
     */
    private val hwAccount: Flow<HWWalletAccount> =
        if (accountKeyId == null) {
            observeSelectedWalletAccount()
        } else {
            getWalletAccounts.observe().map { it?.findByKeyId(accountKeyId) }
        }.mapNotNull { it as? HWWalletAccount }

    private val screenStateFlow =
        combine(hwAccount, confirmation.state, disconnectLce.state) { hwAccount, confirmationDialog, lce ->
            createState(hwAccount, confirmationDialog, lce.loading)
        }

    val state: StateFlow<LceState<DisconnectState>> =
        screenStateFlow
            .withLce(disconnectLce) {
                errorStateMapper.mapToState(
                    error = it,
                    title = stringRes(R.string.disconnectHWWallet_failureTitle),
                    message = stringRes(R.string.disconnect_hardware_wallet_error_message),
                    primaryStyle = ButtonStyle.PRIMARY,
                    secondaryStyle = ButtonStyle.SECONDARY,
                    isSupportFirst = true,
                    icon = R.drawable.ic_disconnect_sheet_info,
                )
            }.stateIn(this)

    private fun createState(
        hwAccount: HWWalletAccount,
        confirmationDialog: ZashiConfirmationState?,
        isLoading: Boolean,
    ): DisconnectState =
        DisconnectState(
            header = stringRes(R.string.disconnectHWWallet_title),
            title =
                if (hwAccount is LedgerAccount) {
                    stringRes(R.string.ledger_disconnect_title)
                } else {
                    stringRes(R.string.deleteKeystoneTitle)
                },
            subtitle = stringRes(R.string.deleteKeystoneDesc),
            warningTitle = stringRes(R.string.disconnectHWWallet_mayInclude),
            warningItems =
                listOf(
                    stringRes(R.string.disconnectHWWallet_bullet1),
                    stringRes(R.string.disconnectHWWallet_bullet2),
                    stringRes(R.string.disconnectHWWallet_bullet3),
                ),
            icon =
                if (hwAccount is LedgerAccount) {
                    co.electriccoin.zcash.ui.design.R.drawable.ic_item_ledger
                } else {
                    co.electriccoin.zcash.ui.design.R.drawable.ic_item_keystone
                },
            connectedTitle = hwAccount.name.takeUnless { it.isBlankText() } ?: vendorLabel(hwAccount),
            connectedStatus = stringRes(R.string.currentlyConnected),
            infoText =
                if (hwAccount is LedgerAccount) {
                    stringRes(R.string.connectedHWInfo_ledger)
                } else {
                    stringRes(R.string.connectedHWInfo)
                },
            disconnectButton =
                ButtonState(
                    text = stringRes(R.string.disconnectHWWallet_button),
                    style = ButtonStyle.DESTRUCTIVE1,
                    isLoading = isLoading,
                    isEnabled = !isLoading,
                    onClick = { onDisconnectClick(hwAccount) }
                ),
            confirmationDialog = confirmationDialog,
            onBack = ::onBack,
        )

    /**
     * The vendor label stands in only for a name that would render empty; a hardware wallet
     * account's own name is what the Wallets & Hardware list shows for it.
     */
    private fun vendorLabel(hwAccount: HWWalletAccount): StringResource =
        if (hwAccount is LedgerAccount) {
            stringRes(R.string.ledgerHW)
        } else {
            stringRes(R.string.keystoneHW)
        }

    private fun StringResource.isBlankText() = this is StringResource.ByString && value.isBlank()

    private fun List<WalletAccount>.findByKeyId(keyId: String): WalletAccount? =
        firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == keyId }

    private fun onBack() = navigationRouter.backFrom(sourceEntryId)

    private fun onDisconnectClick(hwAccount: HWWalletAccount) {
        if (disconnectLce.state.value.loading) return
        val entry = sourceEntryId?.let {
            navigationRouter.activeEntry.value?.takeIf { current -> current.id == it } ?: return
        }
        confirmation.show(
            onConfirmed = { permits ->
                onConfirmDisconnect(hwAccount) {
                    val current = entry?.let { navigationRouter.activeEntry.value }
                    permits() && (entry == null || (current?.id == entry.id &&
                        current.routeActivation == entry.routeActivation))
                }
            },
        ) { confirm, dismiss ->
            ZashiConfirmationState.destructive(
                title = stringRes(R.string.deleteWallet_sheet_title),
                message = stringRes(R.string.disconnectHWWallet_sheetDesc),
                primaryText = stringRes(R.string.disconnectHWWallet_button),
                secondaryText = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                onPrimary = confirm,
                onBack = dismiss,
                primaryStyle = ButtonStyle.DESTRUCTIVE1,
                icon = R.drawable.ic_disconnect_sheet_info,
            )
        }
    }

    private fun onConfirmDisconnect(hwAccount: HWWalletAccount, permits: () -> Boolean) {
        if (disconnectLce.state.value.loading) return
        disconnectLce.execute(permitsRetry = permits) {
            if (!permits() || !disconnect(hwAccount, permits)) return@execute
            navigationRouter.stageResultFrom(sourceEntryId) {
                if (accountKeyId == null) {
                    NavigationCommand.BackToRoot
                } else {
                    NavigationCommand.BackTo(AccountListArgs::class)
                }
            }
        }
    }
}
