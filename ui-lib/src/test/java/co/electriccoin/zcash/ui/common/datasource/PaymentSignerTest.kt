package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Broadcaster
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.Proposal
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PaymentSignerTest {
    @Test
    fun temporarySeedIsClearedEvenWhenTheSdkThrows() = runTest {
        val account = mockk<Account>()
        val proposal = mockk<Proposal>()
        val broadcaster = mockk<Broadcaster>()
        val bytes = byteArrayOf(3, 2, 1)
        val deadline = kotlin.time.Instant.fromEpochSeconds(2_000_000_000)
        var admissions = 0
        coEvery {
            broadcaster.createProposedTransactions(proposal, account, any(), submitDeadline = deadline)
        } answers {
            assertEquals(1, admissions)
            assertContentEquals(byteArrayOf(3, 2, 1), thirdArg<FirstClassByteArray>().byteArray)
            error("fixture")
        }
        val signer = PaymentSigner(account, { true }) { bytes }
        val failure = assertFailsWith<IllegalStateException> {
            signer.create(broadcaster, proposal, deadline) { admissions++ }
        }
        assertEquals("fixture", failure.message)
        assertContentEquals(ByteArray(3), bytes)
    }

    @Test
    fun walletChangeDuringDerivationPreventsAdmission() = runTest {
        val bytes = byteArrayOf(1)
        var current = true
        val signer = PaymentSigner(mockk(), { current }) {
            current = false
            bytes
        }
        assertFailsWith<IllegalStateException> {
            signer.create(mockk(), mockk()) { throw AssertionError("unexpected admission") }
        }
        assertContentEquals(ByteArray(1), bytes)
    }
}
