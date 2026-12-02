package co.electriccoin.zcash.ui.common.model.migration

import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class MigrationBroadcastRecovery(
    val transfer: MigrationRecoveryTransfer?,
    val id: String,
    val submissionUncertain: Boolean,
) {
    internal fun findTransfer(states: MigrationTransferStates?): MigrationTransferState? =
        states?.transfers?.singleOrNull { transfer == it.recoveryIdentity() }

    internal fun permitsRetry(row: MigrationTransferState): Boolean =
        transfer == null || transfer == row.recoveryIdentity()

    internal fun isResolved(states: MigrationTransferStates?): Boolean = findTransfer(states)?.isSent == true

    internal companion object {
        // A pre-upgrade Boolean hold still requires an explicit choice and names no failed transfer.
        val legacy = MigrationBroadcastRecovery(transfer = null, id = "legacy", submissionUncertain = false)

        fun begin(row: MigrationTransferState, id: String = UUID.randomUUID().toString()) =
            MigrationBroadcastRecovery(row.recoveryIdentity(), id, submissionUncertain = true)
    }
}

@Serializable
data class MigrationRecoveryTransfer(
    val id: Long,
    val scheduledHeight: Long,
    val isCrossing: Boolean,
)

internal fun MigrationTransferState.recoveryIdentity() =
    MigrationRecoveryTransfer(id, scheduledHeight, isTransfer)
