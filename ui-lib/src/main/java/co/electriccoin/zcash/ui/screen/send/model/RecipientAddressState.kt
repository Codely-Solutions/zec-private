package co.electriccoin.zcash.ui.screen.send.model

import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType

data class RecipientAddressState(
    val address: String,
    val type: AddressType?,
    val isPqOnly: Boolean = false,
    val lacksShieldedReceiver: Boolean = false,
    val checkUnavailable: Boolean = false,
) {
    internal val isLink get() = address.trimStart().startsWith("zcash:", ignoreCase = true)

    // The Send form saves only the address and revalidates it on restore.
    val paymentType get() = if (isPqOnly || lacksShieldedReceiver) AddressType.Transparent else type

    companion object {
        fun new(address: String, type: AddressType? = null) = RecipientAddressState(address, type)
    }
}

internal val AddressType?.isPublicRecipient: Boolean
    get() = this == AddressType.Transparent || this == AddressType.Tex

internal fun AddressType?.memoForReview(amount: Zatoshi?, memo: MemoState): String? =
    when {
        this !is AddressType.Valid || amount == null -> null
        isPublicRecipient -> if (amount.value > 0L && !memo.hasDraft) "" else null
        else -> (memo as? MemoState.Correct)?.text
    }

internal fun RecipientAddressState.changedMemoRecipient(memo: MemoState): Boolean =
    memo is MemoState.Correct && memo.recipient != null && memo.recipient != address &&
        paymentType is AddressType.Valid && !paymentType.isPublicRecipient

internal fun RecipientAddressState.reviewMemo(amount: Zatoshi?, memo: MemoState): String? =
    if (changedMemoRecipient(memo)) null else paymentType.memoForReview(amount, memo)

internal fun RecipientAddressState.maxMemo(memo: MemoState): String? = when {
    paymentType !is AddressType.Valid || changedMemoRecipient(memo) -> null
    paymentType.isPublicRecipient -> "".takeUnless { memo.hasDraft }
    else -> (memo as? MemoState.Correct)?.text
}
