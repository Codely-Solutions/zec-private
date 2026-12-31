package co.electriccoin.zcash.ui.screen.qrcode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.qrcode.ext.ReceivingSelection
import co.electriccoin.zcash.ui.screen.qrcode.ext.fromReceiveAddressType
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class QrCodeVM(
    accounts: AccountDataSource,
    access: AppAccessSession,
    wallet: WalletWriteAccess,
    private val addressTypeOrdinal: Int,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val shareQR: ShareQRUseCase,
    private val viewOnlyContent: ViewOnlyContent,
) : ViewModel() {
    internal val visit = MutableStateFlow<ScreenVisit?>(null)
    private val receivers = ReceivingSelection(accounts, addressTypeOrdinal)
    internal val state =
        combine(receivers.changes, visit, access.grant, wallet.version, receivers.names) {
                receiver, owner, grant, generation, label ->
            val account = receiver?.account ?: return@combine QrCodeState.Loading
            val name = label?.takeIf { it.first == receiver.identity.id }?.second ?: return@combine QrCodeState.Loading
            val allowed = {
                owner?.isCurrent() == true && owner === visit.value &&
                    access.permits(grant) && wallet.permits(generation) && receivers.permits(receiver)
            }
            if (!allowed()) return@combine QrCodeState.Loading
            val walletAddress = account.fromReceiveAddressType(addressTypeOrdinal)
            if (!allowed()) return@combine QrCodeState.Loading
            if (walletAddress == null) {
                QrCodeState.Unavailable
            } else {
                QrCodeState.Prepared(
                    walletAddress = walletAddress,
                    onAddressCopy = { address ->
                        if (address == walletAddress.address && allowed()) copyToClipboard(address)
                    },
                    onQrCodeShare = {
                        viewModelScope.launch {
                            if (it != walletAddress.address || !allowed()) return@launch
                            shareQR(
                                qrData = walletAddress.address,
                                isAllowed = allowed,
                                shareText = stringRes(R.string.qr_code_share_chooser_text, CURRENCY_TICKER),
                                sharePickerText = stringRes(R.string.qr_code_share_chooser_title, CURRENCY_TICKER),
                                filenamePrefix = "zcash_address_qr_",
                                centerIcon =
                                    if (walletAddress is WalletAddress.Transparent) {
                                        R.drawable.ic_zec_qr_transparent
                                    } else {
                                        R.drawable.ic_zec_qr_shielded
                                    },
                            )
                        }
                    },
                    receiverNotice = if (account.isSpendable) null else {
                        stringRes(R.string.receive_named_notice, name, viewOnlyContent.receiveNotice)
                    },
                    title = addressTitle(account, walletAddress)
                )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = QrCodeState.Loading
        )

    internal fun onBack(entryId: String, visit: ScreenVisit?) {
        if (visit?.isCurrent() != true) return
        navigationRouter.navigateFromVisit(entryId, visit::isCurrent) { NavigationCommand.Back }
    }

    private fun addressTitle(account: WalletAccount, walletAddress: WalletAddress): StringResource =
        when (walletAddress) {
            is WalletAddress.Unified -> {
                when (account) {
                    is KeystoneAccount -> stringRes(R.string.qr_code_wallet_address_shielded_keystone)
                    is LedgerAccount -> stringRes(R.string.accounts_ledger_shieldedAddress)
                    is ViewOnlyAccount -> viewOnlyContent.receiveShieldedTitle
                    is ZodlAccount -> stringRes(R.string.accounts_zashi_shieldedAddress)
                }
            }

            is WalletAddress.Sapling -> {
                when (account) {
                    is KeystoneAccount -> stringRes(R.string.qr_code_wallet_address_sapling_keystone)

                    is LedgerAccount,
                    is ViewOnlyAccount,
                    is ZodlAccount -> stringRes(R.string.receive_saplingAddress)
                }
            }

            is WalletAddress.Transparent -> {
                when (account) {
                    is ViewOnlyAccount -> viewOnlyContent.receiveTransparentTitle

                    is KeystoneAccount,
                    is LedgerAccount,
                    is ZodlAccount -> stringRes(R.string.accounts_zashi_transparentAddress)
                }
            }

            else -> {
                error("Unsupported address type: $walletAddress")
            }
        }
}
