package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.viewingkey.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Authenticate before removing a view-only account and cancelling its migration work.
 * The data source handles selection at deletion time. Keep the address book and metadata.
 */
internal class RemoveViewOnlyAccountUseCase(
    private val getViewOnlyAccount: GetViewOnlyAccountUseCase,
    private val accountDataSource: AccountDataSource,
    private val biometricRepository: BiometricRepository,
    private val migrationAppHooks: MigrationAppHooks,
) {
    /**
     * @return false when there was no view-only account to remove.
     * @throws co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException if the user
     *         dismissed the authentication; nothing was removed.
     * @throws co.electriccoin.zcash.ui.common.repository.BiometricsFailureException if the
     *         authentication failed; nothing was removed.
     */
    suspend operator fun invoke(accountKeyId: String): Boolean =
        withContext(Dispatchers.IO) {
            val account = getViewOnlyAccount(accountKeyId) ?: return@withContext false

            biometricRepository.requestBiometrics(
                BiometricRequest(message = stringRes(R.string.view_only_remove_biometric_message))
            )

            migrationAppHooks.removeAccount(accountKeyId) {
                accountDataSource.deleteAccount(account)
            }
            true
        }
}
