package co.electriccoin.zcash.ui.screen.qrcode.ext

import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

internal suspend fun WalletAccount.fromReceiveAddressType(ordinal: Int): WalletAddress? =
    runCatchingRecoverable {
        when (ReceiveAddressType.fromOrdinal(ordinal)) {
            ReceiveAddressType.Unified -> WalletAddress.Unified.new(unifiedAddress)
            ReceiveAddressType.Sapling -> saplingAddress?.let { WalletAddress.Sapling.new(it) }
            ReceiveAddressType.Transparent -> transparentAddress?.let { WalletAddress.Transparent.new(it) }
            null -> null
        }
    }.getOrNull()

// A balance refresh rebuilds account objects. Only a continuous selection of the same receiver
// may keep a keypad callback or an in-flight share alive.
internal class ReceivingSelection(private val accounts: AccountDataSource, ordinal: Int) {
    private val type = ReceiveAddressType.fromOrdinal(ordinal)
    private var current: Receiver? = null

    val changes = accounts.allAccounts.map { rows ->
        rows?.singleOrNull { it.isSelected }?.let { Receiver(it, identity(it)) }
    }.distinctUntilChangedBy { it?.identity }.onEach { current = it }

    fun permits(receiver: Receiver): Boolean =
        current === receiver && accounts.allAccounts.value?.singleOrNull { it.isSelected }
            ?.let { identity(it) } == receiver.identity

    private fun identity(account: WalletAccount) = Identity(
        account.sdkAccount.accountUuid,
        account.javaClass,
        account.receivingAddress(type),
        accounts.selectionRevision,
    )

    class Receiver(val account: WalletAccount, val identity: Identity)

    data class Identity(val id: AccountUuid, val kind: Class<*>, val address: String?, val revision: Long)
}

internal fun WalletAccount.receivingAddress(type: ReceiveAddressType?): String? = when (type) {
    ReceiveAddressType.Unified -> unifiedAddress
    ReceiveAddressType.Sapling -> saplingAddress
    ReceiveAddressType.Transparent -> transparentAddress
    null -> null
}
