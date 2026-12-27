package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey

internal val BACKUP_FLAG = PreferenceKey("wallet_backup_flag")

interface WalletBackupFlagStorageProvider : BooleanStorageProvider

class WalletBackupFlagStorageProviderImpl(
    override val preferenceHolder: EncryptedPreferenceProvider
) : BaseBooleanStorageProvider(key = BACKUP_FLAG),
    WalletBackupFlagStorageProvider
