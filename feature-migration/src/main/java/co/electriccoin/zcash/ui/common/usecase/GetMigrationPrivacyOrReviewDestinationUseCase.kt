package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.AutomaticServerRepository
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorArgs
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs

/** Immediate uses wallet transport. Automatic transfers carry their own choice for the reviewed account. */
class GetMigrationPrivacyOrReviewDestinationUseCase(
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val automaticServerRepository: AutomaticServerRepository,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
) {
    suspend operator fun invoke(mode: MigrationMode): Any {
        val owner = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        val walletUsesTor = isTorEnabledStorageProvider.get() == true
        return when {
            mode == MigrationMode.IMMEDIATE && walletUsesTor -> MigrationReviewArgs(mode, owner, useTor = true)
            mode == MigrationMode.IMMEDIATE -> MigrationPrivacyArgs(mode, owner)
            automaticServerRepository.isServerCustom() -> MigrationCustomServerTorArgs(mode, owner)
            walletUsesTor -> MigrationBatteryArgs(owner, useTor = true)
            else -> MigrationPrivacyArgs(mode, owner)
        }
    }
}
