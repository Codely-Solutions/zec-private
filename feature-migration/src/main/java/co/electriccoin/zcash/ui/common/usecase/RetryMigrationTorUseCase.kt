package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.work.MigrationScheduler
import kotlin.time.Duration

/** Re-arm normal Tor-protected migration work without changing the account's route. */
class RetryMigrationTorUseCase(
    private val writes: MigrationWalletWrites,
    private val pending: PendingMigrationTorFailureStorageProvider,
    private val tor: IsMigrationTorEnabledStorageProvider,
    private val scheduler: MigrationScheduler,
) {
    internal suspend fun invoke(
        owner: MigrationWriteOwner,
        displayed: MigrationTransferState,
        canRetry: () -> Boolean,
    ): Boolean = writes.mutate(
        owner = owner,
        prepare = { sdk ->
            if (canRetry()) {
                sdk.getMigrationTransferStates()?.transfers?.singleOrNull { displayed.matchesBroadcast(it) }
            } else null
        },
    ) { _, _ ->
        val allowed = pending.get(owner.accountKey) && tor.get(owner.accountKey)
        val stillOwnsRetry = canRetry() && writes.currentAccount(owner) != null
        if (allowed && stillOwnsRetry) {
            scheduler.scheduleAndAwait(owner.accountKey, Duration.ZERO)
            true
        } else false
    } == true
}

private fun MigrationTransferState.matchesBroadcast(current: MigrationTransferState) =
    id == current.id && isTransfer == current.isTransfer && scheduledHeight == current.scheduledHeight &&
        expiryHeight == current.expiryHeight && anchorBoundaryHeight == current.anchorBoundaryHeight &&
        amountZatoshi == current.amountZatoshi && prepLayer == current.prepLayer && prepIndex == current.prepIndex &&
        isProved && current.isProved && !isSent && !current.isSent && current.action == MigrationNextAction.BROADCAST
