package co.electriccoin.zcash.ui.screen.receive

import co.electriccoin.zcash.ui.screen.qrcode.ext.receivingAddress
import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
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
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressState.ColorMode.DEFAULT
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressState.ColorMode.HW_WALLET
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressState.ColorMode.ZASHI
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType.Sapling
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType.Transparent
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType.Unified
import co.electriccoin.zcash.ui.screen.receive.info.ShieldedAddressInfoArgs
import co.electriccoin.zcash.ui.screen.receive.info.TransparentAddressInfoArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

class ReceiveVM(
    private val accounts: AccountDataSource,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
    private val viewOnlyContent: ViewOnlyContent,
    private val observeAccountIcon: ObserveAccountIconUseCase,
    private val walletAccess: WalletWriteAccess,
    private val appAccess: AppAccessSession,
) : ViewModel() {
    private val transparentChoice = MutableStateFlow<Choice?>(null)

    internal fun loading(entryId: String, visit: ScreenVisit?) =
        ReceiveState(items = null, isLoading = true, onBack = { onBack(entryId, visit) })

    internal fun states(entryId: String, visit: ScreenVisit?) =
        combine(
            transparentChoice,
            accounts.selectedAccount,
            observeAccountIcon.observeAll(),
            walletAccess.version,
            appAccess.grant,
        ) { choice, account, colors, generation, grant ->
            if (account == null || !appAccess.permits(grant) || !walletAccess.permits(generation)) {
                return@combine loading(entryId, visit)
            }
            val revision = accounts.selectionRevision
            val current = Choice(entryId, account.sdkAccount.accountUuid, revision, generation, grant)
            val showTransparent = choice == current && account.transparentAddress != null
            val owner = AddressVisit(current) {
                visit?.isCurrent() == true && appAccess.permits(grant) &&
                    walletAccess.permits(generation) && accounts.selectionRevision == revision
            }
            val icon =
                if (account is ZodlAccount) {
                    imageRes(R.drawable.ic_zec_round_full)
                } else {
                    observeAccountIcon.iconOf(colors, account)
                }
            ReceiveState(
                items =
                    listOfNotNull(
                        createAddressState(
                            account = account,
                            icon = icon,
                            address = account.unifiedAddress,
                            type = Unified,
                            isExpanded = !showTransparent,
                            owner = owner
                        ),
                        account.transparentAddress?.let { address -> createAddressState(
                            account = account,
                            icon = icon,
                            address = address,
                            type = Transparent,
                            isExpanded = showTransparent,
                            owner = owner
                        ) },
                    ),
                isLoading = false,
                receiverNotice = if (account.isSpendable) null else {
                    stringRes(R.string.receive_named_notice, account.name, viewOnlyContent.receiveNotice)
                },
                onBack = { onBack(entryId, visit) }
            )
        }

    internal fun onBack(entryId: String, visit: ScreenVisit?) {
        if (visit?.isCurrent() != true) return
        navigationRouter.navigateFromVisit(entryId, visit::isCurrent) { NavigationCommand.Back }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun createAddressState(
        account: WalletAccount,
        icon: ImageResource,
        address: String,
        type: ReceiveAddressType,
        isExpanded: Boolean,
        owner: AddressVisit,
    ): ReceiveAddressState {
        val permits = { owner.permits() && isCurrentAddress(account, address, type) }
        return ReceiveAddressState(
            icon = icon,
            title =
                when (account) {
                    is KeystoneAccount -> {
                        if (type == Unified) {
                            stringRes(R.string.accounts_keystone_shieldedAddress)
                        } else {
                            stringRes(R.string.accounts_keystone_transparentAddress)
                        }
                    }

                    is LedgerAccount -> {
                        if (type == Unified) {
                            stringRes(R.string.accounts_ledger_shieldedAddress)
                        } else {
                            stringRes(R.string.accounts_ledger_transparentAddress)
                        }
                    }

                    is ViewOnlyAccount -> {
                        if (type == Unified) {
                            viewOnlyContent.receiveShieldedTitle
                        } else {
                            viewOnlyContent.receiveTransparentTitle
                        }
                    }

                    is ZodlAccount -> {
                        if (type == Unified) {
                            stringRes(R.string.accounts_zashi_shieldedAddress)
                        } else {
                            stringRes(R.string.accounts_zashi_transparentAddress)
                        }
                    }
                },
            subtitle = stringResByAddress(value = address, ellipsize = Ellipsize.NONE),
            isShielded = type == Unified,
            onCopyClicked = { if (permits()) copyToClipboard(value = address) },
            onQrClicked = {
                if (permits()) {
                    navigationRouter.navigateFromVisit(owner.entryId, permits) {
                        NavigationCommand.Forward(listOf("${NavigationTargets.QR_CODE}/${type.ordinal}"))
                    }
                }
            },
            onRequestClicked = { if (permits()) navigateToRequestZec.openFrom(owner.entryId, type.ordinal, permits) },
            onClick = {
                if (permits()) transparentChoice.value = owner.choice.takeIf { type == Transparent }
            },
            isExpanded = isExpanded,
            colorMode =
                when (account) {
                    is KeystoneAccount,
                    is LedgerAccount,
                    is ViewOnlyAccount -> if (type == Unified) HW_WALLET else DEFAULT

                    is ZodlAccount -> if (type == Unified) ZASHI else DEFAULT
                },
            infoIconButton =
                IconButtonState(
                    when (type) {
                        Sapling,
                        Unified -> {
                            when (account) {
                                is KeystoneAccount -> R.drawable.ic_receive_ks_shielded_info
                                is LedgerAccount -> R.drawable.ic_receive_ks_shielded_info
                                is ViewOnlyAccount -> R.drawable.ic_receive_ks_shielded_info
                                is ZodlAccount -> R.drawable.ic_receive_zashi_shielded_info
                            }
                        }

                        Transparent -> {
                            R.drawable.ic_receive_zcash_info
                        }
                    },
                    onClick = { if (permits()) onAddressInfoClick(owner.entryId, type, permits) }
                )
        )
    }

    private fun isCurrentAddress(account: WalletAccount, address: String, type: ReceiveAddressType): Boolean {
        val current = accounts.allAccounts.value?.singleOrNull { it.isSelected } ?: return false
        return current.javaClass == account.javaClass &&
            current.sdkAccount.accountUuid == account.sdkAccount.accountUuid &&
            current.receivingAddress(type) == address
    }

    private fun onAddressInfoClick(entryId: String, type: ReceiveAddressType, permits: () -> Boolean) =
        navigationRouter.navigateFromVisit(entryId, permits) {
            val route = when (type) {
                Sapling,
                Unified -> ShieldedAddressInfoArgs
                Transparent -> TransparentAddressInfoArgs
            }
            NavigationCommand.Forward(listOf(route))
        }

    private data class Choice(
        val entryId: String,
        val account: AccountUuid,
        val revision: Long,
        val generation: Long,
        val grant: AppAccessSession.Grant?,
    )

    private class AddressVisit(val choice: Choice, val permits: () -> Boolean) {
        val entryId get() = choice.entryId
    }
}
