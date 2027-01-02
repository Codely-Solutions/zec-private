package co.electriccoin.zcash.ui.screen.receive

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

internal enum class ReceiveAddressType {
    Unified,
    Sapling,
    Transparent;

    companion object {
        fun fromOrdinal(ordinal: Int) = entries.getOrNull(ordinal)
    }
}

internal fun WalletAccount.receiveTitle(type: ReceiveAddressType, content: ViewOnlyContent): StringResource {
    if (type == ReceiveAddressType.Sapling) return stringRes(R.string.receive_saplingAddress)
    val shielded = type == ReceiveAddressType.Unified
    return when (this) {
        is KeystoneAccount -> stringRes(
            if (shielded) R.string.accounts_keystone_shieldedAddress else R.string.accounts_keystone_transparentAddress
        )
        is LedgerAccount -> stringRes(
            if (shielded) R.string.accounts_ledger_shieldedAddress else R.string.accounts_ledger_transparentAddress
        )
        is ViewOnlyAccount -> if (shielded) content.receiveShieldedTitle else content.receiveTransparentTitle
        is ZodlAccount -> stringRes(
            if (shielded) R.string.accounts_zashi_shieldedAddress else R.string.accounts_zashi_transparentAddress
        )
    }
}
