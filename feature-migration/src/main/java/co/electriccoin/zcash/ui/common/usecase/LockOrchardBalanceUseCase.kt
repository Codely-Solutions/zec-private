package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.HasLockedOrchardDustStorageProvider

/**
 * Marks the dust balance left behind in Orchard after migration as unspendable. Thin wrapper
 * around the SDK balance lock, now backed by real Rust-side note
 * locking — see its kdoc for details.
 */
class LockOrchardBalanceUseCase(
    private val writes: MigrationWalletWrites,
    private val lockedDust: HasLockedOrchardDustStorageProvider,
) {
    suspend operator fun invoke() {
        val owner = checkNotNull(writes.captureSelected()) { "Migration wallet is unavailable" }
        checkNotNull(writes.mutate(owner) { sdk ->
            sdk.lockRemainingOrchardBalance()
            lockedDust.storeForAccount(owner.accountKey, true)
        }) { "Migration wallet changed" }
    }
}
