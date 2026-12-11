package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.MigrationDriveOnce
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Locks the reviewed Orchard residue and lets Reset drain a native lock already in progress. */
class LockOrchardBalanceUseCase(
    private val accounts: AccountDataSource,
    private val transport: MigrationSubmissionTransport,
    private val walletWrites: WalletWriteAccess,
    private val drive: MigrationDriveOnce,
) {
    suspend operator fun invoke(
        accountKeyId: String,
        wallet: Long,
        ownsVisit: () -> Boolean,
        matchesReviewedBalance: suspend () -> Boolean,
    ): Boolean = drive.withIdleDrive {
        val hasAuthority = { ownsVisit() && walletWrites.permits(wallet) && drive.permitsForeground(accountKeyId) }
        if (!hasAuthority()) return@withIdleDrive false
        val account = accounts.allAccounts.value?.firstOrNull {
            it.isSelected && it.sdkAccount.accountUuid.toStorageKeyId() == accountKeyId
        } ?: return@withIdleDrive false
        val selection = accounts.confirmSelection(account) ?: return@withIdleDrive false
        val canLock = { hasAuthority() && selection.canOperate() }
        if (!canLock()) return@withIdleDrive false
        val locked = transport.withCurrentSdk(accountKeyId) { sdk ->
            walletWrites.write(wallet) {
                if (!canLock()) return@write false
                if (withTimeoutOrNull(BALANCE_READ_TIMEOUT) { matchesReviewedBalance() } != true) return@write false
                val caller = currentCoroutineContext()
                withContext(NonCancellable) {
                    caller.ensureActive()
                    if (!canLock()) return@withContext false
                    sdk.lockRemainingOrchardBalance()
                    true
                }
            }
        }
        check(locked != null || !canLock()) { "Migration account is unavailable" }
        locked == true
    }

    private companion object {
        // A fresh balance can await SDK hydration. Leave time for Reset to drain preparation.
        val BALANCE_READ_TIMEOUT = 5.seconds
    }
}
