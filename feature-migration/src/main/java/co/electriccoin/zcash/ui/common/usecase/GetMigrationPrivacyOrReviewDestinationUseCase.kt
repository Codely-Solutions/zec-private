package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.AutomaticServerRepository
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorArgs
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import kotlinx.coroutines.CancellationException

/** Keep wallet Tor mandatory on immediate sweeps. Otherwise ask before review. */
class GetMigrationPrivacyOrReviewDestinationUseCase(
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val automaticServerRepository: AutomaticServerRepository,
) {
    suspend operator fun invoke(
        mode: MigrationMode,
        expectedOwner: String,
        restartId: String? = null,
    ): Any {
        val walletUsesTor = readWalletTorChoice()
        val owner = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        check(expectedOwner == owner) { "The migration belongs to a different account" }
        return when {
            mode == MigrationMode.IMMEDIATE && walletUsesTor -> MigrationReviewArgs(mode, owner, useTor = true)
            mode == MigrationMode.IMMEDIATE -> MigrationPrivacyArgs(mode, owner)
            automaticServerRepository.isServerCustom() -> MigrationCustomServerTorArgs(mode, owner, restartId)
            walletUsesTor -> MigrationBatteryArgs(owner, useTor = true, restartId = restartId)
            else -> MigrationPrivacyArgs(mode, owner, restartId)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun readWalletTorChoice() = try {
        isTorEnabledStorageProvider.get() == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        error("Could not read the Tor protection setting")
    }
}
