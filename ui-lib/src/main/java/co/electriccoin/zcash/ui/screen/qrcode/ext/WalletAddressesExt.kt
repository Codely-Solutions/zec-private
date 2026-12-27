package co.electriccoin.zcash.ui.screen.qrcode.ext

import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType

internal suspend fun WalletAccount.fromReceiveAddressType(ordinal: Int): WalletAddress? =
    runCatchingRecoverable {
        when (ReceiveAddressType.fromOrdinal(ordinal)) {
            ReceiveAddressType.Unified -> WalletAddress.Unified.new(unifiedAddress)
            ReceiveAddressType.Sapling -> saplingAddress?.let { WalletAddress.Sapling.new(it) }
            ReceiveAddressType.Transparent -> transparentAddress?.let { WalletAddress.Transparent.new(it) }
            null -> null
        }
    }.getOrNull()
