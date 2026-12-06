package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.recoveryIdentity
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Coordinates durable recovery updates while the migration drive owns the submission. */
internal class MigrationBroadcastJournal(private val storage: PendingMigrationTorFailureStorageProvider) {
    suspend fun arm(
        owner: String,
        row: MigrationTransferState,
        previous: MigrationBroadcastRecovery?,
    ): MigrationBroadcastRecovery {
        check(row.recoveryIdentity() !in storage.retiredTransfers(owner)) {
            "The previous migration transfer still needs reconciliation"
        }
        val armed = when {
            previous == null -> MigrationBroadcastRecovery.begin(row)
            previous.transfer == null -> MigrationBroadcastRecovery.begin(row, previous.id)
            else -> previous.copy(submissionUncertain = true)
        }
        if (previous != armed) storage.writeRecovery(owner, armed)
        return armed
    }

    suspend fun restoreIfUnsubmitted(
        owner: String,
        armed: MigrationBroadcastRecovery,
        previous: MigrationBroadcastRecovery?,
    ) {
        if (armed == previous) return
        withContext(NonCancellable) {
            update {
                if (storage.readRecovery(owner) == armed) storage.writeRecovery(owner, previous)
            }
        }
    }

    suspend fun recordTorFailure(owner: String, recovery: MigrationBroadcastRecovery?) {
        // The SDK reports broadcast timeouts as Tor errors. An armed journal remains uncertain.
        if (recovery == null) update {
            if (storage.readRecovery(owner) == null) storage.writeRecovery(owner, MigrationBroadcastRecovery.legacy)
        }
    }

    suspend fun retire(owner: String, requireDurable: Boolean) {
        if (requireDurable) storage.retireRecovery(owner) else update { storage.retireRecovery(owner) }
    }

    suspend fun clear(owner: String, recoveryId: String) {
        update {
            val current = storage.readRecovery(owner)
            if (current?.id == recoveryId) {
                storage.writeRecovery(owner, null)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Evidence can be refreshed later while the held record remains intact.
    suspend fun observesSent(sdk: OrchardMigrationSdk, recovery: MigrationBroadcastRecovery): Boolean =
        try {
            recovery.isResolved(sdk.getMigrationTransferStates())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("Could not verify the held migration transfer (" + e.javaClass.simpleName + ").")
            false
        }

    @Suppress("TooGenericExceptionCaught") // A failed update leaves the durable state authoritative.
    private suspend fun update(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("Could not update migration broadcast recovery (" + e.javaClass.simpleName + ").")
        }
    }
}
