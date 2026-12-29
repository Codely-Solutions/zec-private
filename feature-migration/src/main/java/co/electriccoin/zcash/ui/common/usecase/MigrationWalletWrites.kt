package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.MigrationDriveOnce
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class MigrationWriteOwner(
    val accountKey: String,
    val walletGeneration: Long,
    val selectionRevision: Long,
)

/** Reset closes admission for the captured wallet and drains a migration mutation already in the SDK. */
class MigrationWalletWrites(
    private val accountDataSource: AccountDataSource,
    private val migrationSdk: GetOrchardMigrationSdkUseCase,
    private val walletWrites: WalletWriteAccess,
    private val drive: MigrationDriveOnce,
) {
    internal fun captureSelected(): MigrationWriteOwner? {
        val generation = walletWrites.token()
        val revision = accountDataSource.selectionRevision
        val account = selectedAccount() ?: return null
        return MigrationWriteOwner(account.sdkAccount.accountUuid.toStorageKeyId(), generation, revision)
            .takeIf { currentAccount(it) != null }
    }

    internal fun currentAccount(owner: MigrationWriteOwner): WalletAccount? =
        selectedAccount()?.takeIf {
            walletWrites.permits(owner.walletGeneration) && !drive.isResetPending() &&
                accountDataSource.selectionRevision == owner.selectionRevision &&
                it.sdkAccount.accountUuid.toStorageKeyId() == owner.accountKey
        }

    internal fun observeCurrent(owner: MigrationWriteOwner) =
        combine(accountDataSource.allAccounts, accountDataSource.selectionChecks, walletWrites.version) { _, _, _ ->
            currentAccount(owner) != null
        }.distinctUntilChanged()

    internal suspend fun capturePermit(owner: MigrationWriteOwner): (() -> Boolean)? {
        val account = currentAccount(owner) ?: return null
        return accountDataSource.confirmSelection(account)?.let { confirmed ->
            val permit = { confirmed.canOperate() && currentAccount(owner) != null }
            permit.takeIf { it() }
        }
    }

    private suspend fun confirmedAccount(owner: MigrationWriteOwner): WalletAccount? =
        currentAccount(owner)?.takeIf { accountDataSource.isCommittedSelection(it) && currentAccount(owner) != null }

    private fun selectedAccount() = accountDataSource.allAccounts.value?.firstOrNull { it.isSelected }

    internal suspend fun updateForOwner(owner: MigrationWriteOwner, update: suspend () -> Boolean): Boolean =
        walletWrites.write(owner.walletGeneration) {
            confirmedAccount(owner) != null && update()
        } == true

    internal suspend fun <Result : Any> mutate(
        owner: MigrationWriteOwner,
        commit: suspend (OrchardMigrationSdk) -> Result,
    ): Result? = mutate(owner, prepare = { Unit }) { sdk, _ -> commit(sdk) }

    internal suspend fun <Prepared : Any, Result : Any> mutate(
        owner: MigrationWriteOwner,
        prepare: suspend (OrchardMigrationSdk) -> Prepared?,
        commit: suspend (OrchardMigrationSdk, Prepared) -> Result,
    ): Result? = drive.withIdleDrive {
        walletWrites.write(owner.walletGeneration) {
            val sdk = confirmedAccount(owner)?.let { migrationSdk.fromHydratedAccounts(owner.accountKey) }
            val prepared = sdk?.let { prepare(it) }
            if (sdk == null || prepared == null) {
                null
            } else {
                val caller = currentCoroutineContext()
                withContext(NonCancellable) {
                    caller.ensureActive()
                    val account = confirmedAccount(owner)
                    caller.ensureActive()
                    if (account == null) null else commit(sdk, prepared)
                }
            }
        }
    }
}
