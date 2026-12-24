package co.electriccoin.zcash.ui.screen.migration.review

import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.Zatoshi
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal fun sweepFixture() = mockk<Proposal> {
    every { totalFeeRequired() } returns Zatoshi(1_000L)
    every { transactionCount() } returns 1
    every { totalPaymentAmount() } returns Zatoshi(499_000L)
    every { changeAmount() } returns Zatoshi(0L)
    every { amountDrawnFrom(any()) } returns Zatoshi(0L)
    every { amountDrawnFrom(TransactionPool.ORCHARD) } returns Zatoshi(500_000L)
}

class OrchardPaymentTest {
    @Test
    fun amountComesFromTheProposalEvenWhenTheEarlierBalanceWasHigher() {
        val proposal = sweepFixture()
        assertEquals(Zatoshi(499_000L), proposal.orchardPayment(Zatoshi(600_000L)))
        assertFailsWith<IllegalStateException> { proposal.orchardPayment(Zatoshi(490_000L)) }
    }

    @Test
    fun refuseMixedPoolsMultipleStepsChangeAndUnbalancedAmounts() {
        val cases = listOf<Proposal.() -> Unit>(
            { every { transactionCount() } returns 2 },
            { every { amountDrawnFrom(TransactionPool.SAPLING) } returns Zatoshi(1L) },
            { every { changeAmount() } returns Zatoshi(1L) },
            { every { totalPaymentAmount() } returns Zatoshi(500_000L) },
        )
        cases.forEach { alter ->
            val proposal = sweepFixture().apply(alter)
            assertFailsWith<IllegalStateException> { proposal.orchardPayment(Zatoshi(500_000L)) }
        }
    }
}
