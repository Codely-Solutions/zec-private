package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.Proposal
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool
import io.mockk.every
import io.mockk.mockk

internal fun poolProposal(secondInput: ValuePool, payment: ValuePool, change: ValuePool): Proposal {
    fun input(pool: ValuePool) = ProposalOuterClass.ProposedInput.newBuilder().setReceivedOutput(
        ProposalOuterClass.ReceivedOutput.newBuilder().setValuePool(pool).setValue(50_000L)
    )
    val step = ProposalOuterClass.ProposalStep.newBuilder()
        .addInputs(input(ValuePool.Sapling))
        .addInputs(input(secondInput))
        .addPaymentOutputPools(ProposalOuterClass.PaymentOutputPool.newBuilder().setValuePool(payment))
        .setBalance(
            ProposalOuterClass.TransactionBalance.newBuilder()
                .addProposedChange(ProposalOuterClass.ChangeValue.newBuilder().setValuePool(change))
        )
    val bytes = ProposalOuterClass.Proposal.newBuilder().addSteps(step).build().toByteArray()
    return mockk { every { toByteArray() } returns bytes }
}
