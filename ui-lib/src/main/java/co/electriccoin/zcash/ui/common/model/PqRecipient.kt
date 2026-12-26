package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.R

// ZIP 273 minimum for a payment to a ZIP 333 output.
private const val PQ_MINIMUM = 57L

internal fun pqRecipientError(account: WalletAccount, amount: Zatoshi?): Int? =
    when {
        account !is ZodlAccount -> R.string.private_pq_hardware
        amount != null && amount.value < PQ_MINIMUM -> R.string.private_pq_minimum
        else -> null
    }

// WalletAddress constructors only wrap text. Recheck the exact destination at proposal creation.
internal suspend fun Synchronizer.paymentRecipient(
    address: String,
    account: WalletAccount,
    amount: Zatoshi,
    hasMemo: Boolean,
): WalletAddress =
    when (validateAddress(address)) {
        AddressType.Unified -> if (isTPQAddress(address)) {
            require(!hasMemo && pqRecipientError(account, amount) == null)
            WalletAddress.TPQ.new(address)
        } else {
            require(!hasMemo || canReceiveMemo(address))
            WalletAddress.Unified.new(address)
        }
        AddressType.Shielded -> WalletAddress.Sapling.new(address)
        AddressType.Transparent -> WalletAddress.Transparent.new(address)
        AddressType.Tex -> WalletAddress.Tex.new(address)
        is AddressType.Invalid -> error("Invalid recipient")
    }
