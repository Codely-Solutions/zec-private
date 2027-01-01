package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.io.IOException

/** Account-specific hint for reopening migration progress after a Tor failure. */
interface PendingMigrationTorFailureStorageProvider : BooleanStorageProvider {
    /** Reads the pending Tor-failure flag for the explicitly supplied account key, bypassing the selected account. */
    suspend fun get(accountKeyId: String): Boolean

    /** Writes the pending Tor-failure flag for the explicitly supplied account key, bypassing the selected account. */
    suspend fun store(accountKeyId: String, value: Boolean)
}

// A missing hint can delay recovery guidance. It must never override a committed plan change or warning.
internal suspend fun PendingMigrationTorFailureStorageProvider.updateRecoveryHint(
    accountKeyId: String,
    pending: Boolean,
) {
    try {
        store(accountKeyId, pending)
    } catch (_: IOException) {
        migrationLog("Could not save the migration Tor recovery hint.")
    }
}

class PendingMigrationTorFailureStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
    private val accountDataSource: AccountDataSource,
) : PendingMigrationTorFailureStorageProvider {
    override suspend fun get(): Boolean = default(currentAccountUuid()).getValue(preferenceHolder())

    override suspend fun get(accountKeyId: String): Boolean = default(accountKeyId).getValue(preferenceHolder())

    override suspend fun store(value: Boolean) = default(currentAccountUuid()).putValue(preferenceHolder(), value)

    override suspend fun store(accountKeyId: String, value: Boolean) =
        default(accountKeyId).putValue(preferenceHolder(), value)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observe(): Flow<Boolean> =
        accountDataSource.selectedAccount.flatMapLatest { account ->
            if (account == null) {
                flowOf(false)
            } else {
                flow { emitAll(default(account.sdkAccount.accountUuid.toStorageKeyId()).observe(preferenceHolder())) }
            }
        }

    override suspend fun clear() = default(currentAccountUuid()).clear(preferenceHolder())

    override suspend fun flip() = store(!get())

    private suspend fun currentAccountUuid(): String =
        accountDataSource
            .getSelectedAccount()
            .sdkAccount.accountUuid
            .toStorageKeyId()

    private fun default(accountUuid: String) =
        BooleanPreferenceDefault(
            key = PreferenceKey("pending_migration_tor_failure_$accountUuid"),
            defaultValue = false
        )
}
