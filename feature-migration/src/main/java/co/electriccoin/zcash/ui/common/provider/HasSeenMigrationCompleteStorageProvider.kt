package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

interface HasSeenMigrationCompleteStorageProvider {
    suspend fun markSeen(accountKey: String)
    fun observe(accountKey: String): Flow<Boolean>
}

class HasSeenMigrationCompleteStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
) : HasSeenMigrationCompleteStorageProvider {
    override suspend fun markSeen(accountKey: String) = default(accountKey).putValue(preferenceHolder(), true)

    override fun observe(accountKey: String): Flow<Boolean> =
        flow { emitAll(default(accountKey).observe(preferenceHolder())) }

    private fun default(accountKey: String) =
        BooleanPreferenceDefault(key = PreferenceKey("has_seen_migration_complete_$accountKey"), defaultValue = false)
}
