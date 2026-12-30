package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.TransactionRecipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransactionRepositorySelectDisplayRecipientTest {
    @Test
    fun selectDisplayRecipient_prefersExternalRegardlessOfOrder() {
        val external = TransactionRecipient(addressValue = "external-address", accountUuid = null)
        val internal = TransactionRecipient(addressValue = "internal-address", accountUuid = accountUuid())

        assertEquals("external-address", receiptRecipient(listOf(internal, external), accountUuid()).address)
        assertEquals("external-address", receiptRecipient(listOf(external, internal), accountUuid()).address)
    }

    @Test
    fun selectDisplayRecipient_internalOnly_returnsItsStoredAddress() {
        val internal = TransactionRecipient(addressValue = "internal-address", accountUuid = accountUuid())

        assertEquals("internal-address", receiptRecipient(listOf(internal), accountUuid()).address)
    }

    @Test
    fun selectDisplayRecipient_internalWithNullAddressOnly_returnsNull() {
        val internal = TransactionRecipient(addressValue = null, accountUuid = accountUuid())

        assertNull(receiptRecipient(listOf(internal), accountUuid()).address)
    }

    @Test
    fun selectDisplayRecipient_emptyList_returnsNull() {
        assertNull(receiptRecipient(emptyList(), accountUuid()).address)
    }

    @Test
    fun paymentsExcludeChangeAndDistinguishMissingAddressesFromAccountLookups() {
        val owner = accountUuid()
        val other = AccountUuid.new(ByteArray(16) { 42 })
        val change = TransactionRecipient(addressValue = "change", accountUuid = owner)
        val unknown = TransactionRecipient(addressValue = null, accountUuid = null)
        val first = TransactionRecipient(addressValue = "first", accountUuid = null)
        val second = TransactionRecipient(addressValue = "second", accountUuid = null)
        val transfer = TransactionRecipient(addressValue = null, accountUuid = other)
        assertEquals(ReceiptRecipient(), receiptRecipient(listOf(change, unknown), owner))
        assertEquals(ReceiptRecipient("first"), receiptRecipient(listOf(change, first), owner))
        val split = listOf(change, first, first)
        assertEquals(ReceiptRecipient("first"), receiptRecipient(split, owner))
        org.junit.Assert.assertFalse(hasOneExternalPayment(split, owner))
        assertEquals(
            ReceiptRecipient("first", kind = RecipientKind.MULTIPLE),
            receiptRecipient(listOf(change, first, second), owner)
        )
        assertEquals(
            ReceiptRecipient(account = other, kind = RecipientKind.WALLET_ADDRESS),
            receiptRecipient(listOf(change, transfer), owner)
        )
        assertEquals(ReceiptRecipient("change"), receiptRecipient(listOf(change, transfer), other))
    }

    @Test
    fun missingDetailsCannotIdentifyChangeAsThePayee() {
        val owner = accountUuid()
        val internal = TransactionRecipient(addressValue = "change", accountUuid = owner)
        val lookup = TransactionRecipient(addressValue = null, accountUuid = owner)
        val payee = TransactionRecipient(addressValue = "payee", accountUuid = null)
        assertEquals(ReceiptRecipient(), receiptRecipient(listOf(internal), owner, awaitingDetails = true))
        assertEquals(ReceiptRecipient(), receiptRecipient(listOf(lookup), owner, awaitingDetails = true))
        assertEquals(
            ReceiptRecipient("payee"),
            receiptRecipient(listOf(internal, payee), owner, awaitingDetails = true)
        )
        assertEquals(false, hasOneExternalPayment(listOf(payee), owner, awaitingDetails = true))
        assertEquals(true, hasOneExternalPayment(listOf(payee), owner))
        assertEquals(ReceiptRecipient("change"), receiptRecipient(listOf(internal), owner))
    }

    private fun accountUuid(): AccountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
}
