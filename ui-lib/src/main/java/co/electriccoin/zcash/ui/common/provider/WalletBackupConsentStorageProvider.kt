package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey

interface WalletBackupConsentStorageProvider : BooleanStorageProvider

class WalletBackupConsentStorageProviderImpl(
    override val preferenceHolder: EncryptedPreferenceProvider
) : BaseBooleanStorageProvider(key = WALLET_BACKUP_CONSENT_KEY),
    WalletBackupConsentStorageProvider

internal val WALLET_BACKUP_CONSENT_KEY = PreferenceKey("wallet_backup_consent")
