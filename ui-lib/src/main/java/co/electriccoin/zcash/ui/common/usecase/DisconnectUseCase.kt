package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.model.HWWalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.loggableNot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DisconnectUseCase(
    private val accountDataSource: AccountDataSource,
    private val biometricRepository: BiometricRepository,
    private val migrationAppHooks: MigrationAppHooks,
) {
    private val logger = loggableNot("DisconnectUseCase")

    /**
     * Coordinate deletion with migration cleanup. The data source clears the Ledger binding and
     * applies the software fallback only if the deleted account is still selected.
     */
    suspend operator fun invoke(hwAccount: HWWalletAccount) =
        withContext(Dispatchers.IO) {
            biometricRepository.requestBiometrics(
                BiometricRequest(message = stringRes(R.string.disconnect_hardware_wallet_biometric_message))
            )

            migrationAppHooks.removeAccount(hwAccount.sdkAccount.accountUuid.toStorageKeyId()) {
                accountDataSource.deleteAccount(hwAccount)
            }

            logger("deleteAccount success")
        }
}
