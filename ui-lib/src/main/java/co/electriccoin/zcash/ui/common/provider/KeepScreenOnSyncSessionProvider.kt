package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey

/** Imports need a separate session because they have no wallet recovery state. */
interface KeepScreenOnSyncSessionProvider : NullableBooleanStorageProvider {
    suspend fun saveChoice(enabled: Boolean, forImport: Boolean)
}

class KeepScreenOnSyncSessionProviderImpl(
    override val preferenceHolder: StandardPreferenceProvider,
) : BaseNullableBooleanStorageProvider(
        key = PreferenceKey("keep_screen_on_sync_session"),
    ),
    KeepScreenOnSyncSessionProvider {
    override suspend fun saveChoice(enabled: Boolean, forImport: Boolean) {
        preferenceHolder().putStringsWithRollback(
            mapOf(
                IsKeepScreenOnDuringRestoreProvider.choiceKey to enabled.toString(),
                default.key to (enabled && forImport).toString()
            )
        )
    }
}
