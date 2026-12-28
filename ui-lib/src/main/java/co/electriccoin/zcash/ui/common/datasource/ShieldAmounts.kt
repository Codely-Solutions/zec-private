package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool

internal data class ShieldAmounts(val publicInput: Zatoshi, val fee: Zatoshi, val shielded: Zatoshi)

// The SDK can select a subset of transparent receivers. Only the proposal defines the amount moved.
internal fun ShieldTransactionProposal.reviewAmounts(): ShieldAmounts {
    val steps = ProposalOuterClass.Proposal.parseFrom(proposal.toByteArray()).stepsList
    require(steps.isNotEmpty())
    var total = Zatoshi.ZERO
    var net = Zatoshi.ZERO
    var fee = Zatoshi.ZERO
    for (step in steps) {
        require(step.isShielding && step.paymentOutputPoolsCount == 0 && step.inputsCount > 0)
        val received = step.inputsList.fold(Zatoshi.ZERO) { sum, input ->
            require(input.hasReceivedOutput() && input.receivedOutput.valuePool == ValuePool.Transparent)
            sum + Zatoshi(input.receivedOutput.value)
        }
        val change = step.balance.proposedChangeList.fold(Zatoshi.ZERO) { sum, output ->
            require(!output.isEphemeral && output.valuePool in setOf(ValuePool.Orchard, ValuePool.Ironwood))
            sum + Zatoshi(output.value)
        }
        val cost = Zatoshi(step.balance.feeRequired)
        require(change > Zatoshi.ZERO && received == change + cost)
        total += received
        net += change
        fee += cost
    }
    require(fee == proposal.totalFeeRequired())
    return ShieldAmounts(total, fee, net)
}
