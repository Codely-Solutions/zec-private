package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** An upgrade can interrupt a run on a wallet other than the one currently displayed. */
interface MigrationUpgradeNoticeStorageProvider {
    suspend fun markPending(accountKeyId: String)
    suspend fun clear(accountKeyId: String)
    fun observePending(accountKeyId: String): Flow<Boolean>
}

class MigrationUpgradeNoticeStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
) : MigrationUpgradeNoticeStorageProvider {
    override suspend fun markPending(accountKeyId: String) = default(accountKeyId).putValue(preferenceHolder(), true)

    override suspend fun clear(accountKeyId: String) = default(accountKeyId).clear(preferenceHolder())

    override fun observePending(accountKeyId: String): Flow<Boolean> =
        flow { emitAll(default(accountKeyId).observe(preferenceHolder())) }

    private fun default(accountKeyId: String) =
        BooleanPreferenceDefault(
            key = PreferenceKey("migration_upgrade_notice_pending_$accountKeyId"),
            defaultValue = false,
        )
}
