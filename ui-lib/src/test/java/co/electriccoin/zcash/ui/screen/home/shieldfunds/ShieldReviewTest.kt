package co.electriccoin.zcash.ui.screen.home.shieldfunds

import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool
import co.electriccoin.zcash.ui.common.datasource.ShieldAmounts
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.reviewAmounts
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ShieldReviewTest {
    @Test
    fun exactNetIncludesAllShieldedOutputsAndRejectsMismatches() {
        assertEquals(ShieldAmounts(Zatoshi(250_000), Zatoshi(15_000), Zatoshi(235_000)), fixture().reviewAmounts())
        assertFailsWith<IllegalArgumentException> { fixture(fee = 10_000).reviewAmounts() }
        assertFailsWith<IllegalArgumentException> { fixture(output = ValuePool.Transparent).reviewAmounts() }
        assertFailsWith<IllegalArgumentException> { fixture(input = ValuePool.Orchard).reviewAmounts() }
        assertFailsWith<IllegalArgumentException> { fixture(shielding = false).reviewAmounts() }
    }

    @Test
    fun staleOrReplacedReviewCannotApprove() = runTest {
        val review = ShieldReview()
        var active = true
        val proposal = fixture()
        fun ask() = async(start = CoroutineStart.UNDISPATCHED) { review.confirm(proposal) { active } }
        val first = ask()
        val old = assertNotNull(review.pending)
        assertFalse(ask().await())
        active = false
        old.approve()
        assertFalse(first.await())
        active = true
        val second = ask()
        old.approve()
        assertFalse(second.isCompleted)
        assertNotNull(review.pending).approve()
        assertTrue(second.await())
        val third = ask()
        review.close()
        assertFalse(third.await())
        assertFalse(ask().await())
    }

    private fun fixture(
        fee: Long = 15_000L,
        input: ValuePool = ValuePool.Transparent,
        output: ValuePool = ValuePool.Orchard,
        shielding: Boolean = true,
    ): ShieldTransactionProposal {
        val step = ProposalOuterClass.ProposalStep.newBuilder()
            .setIsShielding(shielding)
            .addInputs(
                ProposalOuterClass.ProposedInput.newBuilder().setReceivedOutput(
                    ProposalOuterClass.ReceivedOutput.newBuilder().setValuePool(input).setValue(250_000L)
                )
            )
            .setBalance(
                ProposalOuterClass.TransactionBalance.newBuilder().setFeeRequired(fee)
                    .addProposedChange(
                        ProposalOuterClass.ChangeValue.newBuilder().setValuePool(output).setValue(135_000L)
                    )
                    .addProposedChange(
                        ProposalOuterClass.ChangeValue.newBuilder().setValuePool(output).setValue(100_000L)
                    )
            )
        val bytes = ProposalOuterClass.Proposal.newBuilder().addSteps(step).build().toByteArray()
        val sdk = mockk<Proposal> {
            every { toByteArray() } returns bytes
            every { totalFeeRequired() } returns Zatoshi(fee)
        }
        return ShieldTransactionProposal(sdk)
    }
}
