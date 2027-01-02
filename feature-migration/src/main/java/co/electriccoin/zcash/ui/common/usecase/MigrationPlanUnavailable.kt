package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk

internal class MigrationPlanUnavailable : IllegalStateException("Review the existing migration before signing")

// On an active run the SDK reuses persisted transactions without consulting a new proposal handle.
// Match the terms shown in the review before reusing the original signing request.
internal suspend fun OrchardMigrationSdk.requireReviewedMigration(schedule: MigrationSchedule): Long {
    val states = getMigrationTransferStates() ?: throw MigrationPlanUnavailable()
    states.requireReviewedMigration(schedule)
    return states.tipHeight
}

internal fun MigrationTransferStates.requireReviewedMigration(schedule: MigrationSchedule) {
    if (!matches(schedule)) throw MigrationPlanUnavailable()
}

private fun MigrationTransferStates.matches(schedule: MigrationSchedule): Boolean {
    val rows = transfers
    val byId = rows.associateByTo(mutableMapOf()) { it.id }
    if (schedule.transfers.isEmpty() || byId.size != rows.size) return false
    val transfersMatch = schedule.transfers.all { transfer ->
        byId.remove(transfer.id)?.matches(transfer) == true
    }
    val preparationsMatch = schedule.preparations.all { split ->
        val row = byId.remove(split.id) ?: return@all false
        !row.isTransfer && row.prepLayer == split.layer && row.prepIndex == split.index &&
            row.scheduledHeight == split.broadcastHeight && row.dependsOn == split.dependsOn
    }
    return transfersMatch && preparationsMatch && byId.isEmpty()
}

private fun MigrationTransferState.matches(transfer: TransferProposal) =
    isTransfer && amountZatoshi == transfer.amountZatoshi &&
        scheduledHeight == transfer.nextExecutableAfterHeight && expiryHeight == transfer.expiryHeight

internal suspend fun OrchardMigrationSdk.hasCommittedMigration() =
    getMigrationStateUnreconciled() is MigrationState.InProgress
