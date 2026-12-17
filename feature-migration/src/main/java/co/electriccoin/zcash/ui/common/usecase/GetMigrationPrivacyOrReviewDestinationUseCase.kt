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

/** Immediate sweeps follow the wallet route. Scheduled plans carry their own explicit choice. */
class GetMigrationPrivacyOrReviewDestinationUseCase(
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val automaticServerRepository: AutomaticServerRepository,
) {
    suspend operator fun invoke(
        mode: MigrationMode,
        expectedOwner: String? = null,
    ): Any {
        val walletUsesTor = readWalletTorChoice()
        val owner = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        check(expectedOwner == null || expectedOwner == owner) { "The migration belongs to a different account" }
        return when {
            mode == MigrationMode.IMMEDIATE && walletUsesTor -> MigrationReviewArgs(mode, owner)
            mode == MigrationMode.IMMEDIATE -> MigrationPrivacyArgs(mode, owner)
            automaticServerRepository.isServerCustom() -> MigrationCustomServerTorArgs(mode, owner)
            walletUsesTor -> MigrationBatteryArgs(owner, useTor = true)
            else -> MigrationPrivacyArgs(mode, owner)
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
