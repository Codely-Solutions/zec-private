package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey

interface WalletBackupFlagStorageProvider : BooleanStorageProvider {
    suspend fun markBackedUpIfAllowed(canCommit: () -> Boolean): Boolean
}

class WalletBackupFlagStorageProviderImpl(
    override val preferenceHolder: EncryptedPreferenceProvider
) : BaseBooleanStorageProvider(key = PreferenceKey("wallet_backup_flag")),
    WalletBackupFlagStorageProvider {
    override suspend fun markBackedUpIfAllowed(canCommit: () -> Boolean): Boolean =
        preferenceHolder().putStringWithRollbackIfAllowed(default.key, true.toString(), canCommit)
}
