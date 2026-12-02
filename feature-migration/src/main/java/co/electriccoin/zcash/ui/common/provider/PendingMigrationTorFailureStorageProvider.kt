package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.preference.model.entry.StringPreferenceDefault
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Persists a pending or interrupted migration broadcast for its original wallet account. */
interface PendingMigrationTorFailureStorageProvider : BooleanStorageProvider {
    suspend fun readRecovery(accountKeyId: String): MigrationBroadcastRecovery?

    fun observeRecovery(accountKeyId: String): Flow<MigrationBroadcastRecovery?>

    suspend fun writeRecovery(accountKeyId: String, recovery: MigrationBroadcastRecovery?)

    suspend fun get(accountKeyId: String): Boolean = readRecovery(accountKeyId) != null

    suspend fun store(accountKeyId: String, value: Boolean) =
        writeRecovery(accountKeyId, MigrationBroadcastRecovery.legacy.takeIf { value })
}

class PendingMigrationTorFailureStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
    private val accountDataSource: AccountDataSource,
) : PendingMigrationTorFailureStorageProvider {
    override suspend fun get(): Boolean = get(currentAccountUuid())

    override suspend fun readRecovery(accountKeyId: String): MigrationBroadcastRecovery? =
        preference(accountKeyId).getValue(preferenceHolder()).decodeRecovery()

    override fun observeRecovery(accountKeyId: String): Flow<MigrationBroadcastRecovery?> =
        flow { emitAll(preference(accountKeyId).observe(preferenceHolder()).map { it.decodeRecovery() }) }

    override suspend fun store(value: Boolean) = store(currentAccountUuid(), value)

    override suspend fun writeRecovery(accountKeyId: String, recovery: MigrationBroadcastRecovery?) =
        preferenceHolder().putStringWithRollback(
            preference(accountKeyId).key,
            recovery?.let { Json.encodeToString(it) },
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observe(): Flow<Boolean> =
        accountDataSource.selectedAccount.flatMapLatest { account ->
            if (account == null) {
                flowOf(false)
            } else {
                observeRecovery(account.sdkAccount.accountUuid.toStorageKeyId()).map { it != null }
            }
        }

    override suspend fun clear() = writeRecovery(currentAccountUuid(), null)

    override suspend fun flip() = store(!get())

    private suspend fun currentAccountUuid(): String =
        accountDataSource.getSelectedAccount().sdkAccount.accountUuid.toStorageKeyId()

    private fun preference(accountUuid: String) =
        StringPreferenceDefault(PreferenceKey("pending_migration_tor_failure_$accountUuid"), "")
}

private fun String.decodeRecovery(): MigrationBroadcastRecovery? =
    when (this) {
        "", "false" -> null
        "true" -> MigrationBroadcastRecovery.legacy
        else -> try {
            Json.decodeFromString<MigrationBroadcastRecovery>(this)
        } catch (_: SerializationException) {
            MigrationBroadcastRecovery.legacy
        }
    }
