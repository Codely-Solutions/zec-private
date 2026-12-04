package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.loggableNot
import co.electriccoin.zcash.viewingkey.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Removes a view-only account from this device, shaped like DisconnectUseCase for a hardware wallet:
 * the user authenticates first, the SDK account is deleted, then any leftover migration work is
 * cancelled. The account flow supplies the fallback if the selection is gone.
 * The address book and account metadata remain. Reset Zodl owns full metadata removal.
 *
 * Resolve the ID to a view-only account before asking for authentication.
 */
internal class RemoveViewOnlyAccountUseCase(
    private val getViewOnlyAccount: GetViewOnlyAccountUseCase,
    private val accountDataSource: AccountDataSource,
    private val biometricRepository: BiometricRepository,
    private val migrationAppHooks: MigrationAppHooks,
    private val appAccessSession: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
) {
    private val logger = loggableNot("RemoveViewOnlyAccount")

    /**
     * @return false when the account is missing or this request loses authority before deletion.
     * @throws co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException if the user
     *         dismissed the authentication; nothing was removed.
     * @throws co.electriccoin.zcash.ui.common.repository.BiometricsFailureException if the
     *         authentication failed; nothing was removed.
     */
    suspend operator fun invoke(accountKeyId: String, ownsEntry: () -> Boolean): Boolean {
        val grant = appAccessSession.captureCurrentGrant()
        val generation = walletWriteAccess.token()
        val caller = currentCoroutineContext()
        val canRemove = { caller.isActive && grant() && ownsEntry() && walletWriteAccess.permits(generation) }
        return withContext(Dispatchers.IO) {
            val account = if (canRemove()) getViewOnlyAccount.current(accountKeyId) else null
            if (account == null || !canRemove()) return@withContext false

            biometricRepository.requestBiometrics(
                BiometricRequest(message = stringRes(R.string.view_only_remove_biometric_message))
            )

            val canDelete = { canRemove() && getViewOnlyAccount.current(accountKeyId) != null }
            walletWriteAccess.write(generation) {
                if (!canDelete()) return@write false
                withContext(NonCancellable) {
                    val removed = accountDataSource.deleteAccountIfAuthorized(account, canDelete)
                    if (removed) cancelRemovedAccountWork(accountKeyId)
                    removed
                }
            } ?: false
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun cancelRemovedAccountWork(accountKeyId: String) {
        try {
            migrationAppHooks.cancelMigrationWork(accountKeyId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("Could not cancel removed account work (${e.javaClass.simpleName})")
        }
    }
}
