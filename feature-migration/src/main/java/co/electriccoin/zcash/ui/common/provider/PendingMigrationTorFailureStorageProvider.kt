package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.preference.model.entry.StringPreferenceDefault
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.MigrationRecoveryTransfer
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

interface MigrationRecoveryStorage {
    suspend fun readRecovery(accountKeyId: String): MigrationBroadcastRecovery?

    fun observeRecovery(accountKeyId: String): Flow<MigrationBroadcastRecovery?>

    suspend fun writeRecovery(accountKeyId: String, recovery: MigrationBroadcastRecovery?)

    suspend fun retireRecovery(accountKeyId: String)

    suspend fun retiredTransfers(accountKeyId: String): Set<MigrationRecoveryTransfer>

    suspend fun eraseAccountRecovery(accountKeyId: String)
}

/** Persists a pending or interrupted migration broadcast for its original wallet account. */
interface PendingMigrationTorFailureStorageProvider : BooleanStorageProvider, MigrationRecoveryStorage {
    suspend fun get(accountKeyId: String): Boolean = readRecovery(accountKeyId) != null

    suspend fun store(accountKeyId: String, value: Boolean) =
        writeRecovery(accountKeyId, MigrationBroadcastRecovery.legacy.takeIf { value })
}

class PendingMigrationTorFailureStorageProviderImpl(
    preferenceHolder: StandardPreferenceProvider,
    private val accountDataSource: AccountDataSource,
) : PendingMigrationTorFailureStorageProvider,
    MigrationRecoveryStorage by MigrationRecoveryPreferences(preferenceHolder) {
    override suspend fun get(): Boolean = get(currentAccountUuid())

    override suspend fun store(value: Boolean) = store(currentAccountUuid(), value)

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
}

private class MigrationRecoveryPreferences(
    private val preferenceHolder: StandardPreferenceProvider,
) : MigrationRecoveryStorage {
    private val updates = Mutex()

    override suspend fun readRecovery(accountKeyId: String): MigrationBroadcastRecovery? =
        readJournal(accountKeyId).active

    override fun observeRecovery(accountKeyId: String): Flow<MigrationBroadcastRecovery?> =
        flow { emitAll(preference(accountKeyId).observe(preferenceHolder()).map { it.decodeJournal().active }) }

    override suspend fun writeRecovery(accountKeyId: String, recovery: MigrationBroadcastRecovery?) =
        updateJournal(accountKeyId) { it.copy(active = recovery) }

    override suspend fun retireRecovery(accountKeyId: String) = updateJournal(accountKeyId) { journal ->
        val active = journal.active ?: return@updateJournal journal
        val transfer = active.transfer
        if (transfer == null || journal.retired.any { it.transfer == transfer }) {
            journal.copy(active = null)
        } else {
            journal.copy(active = null, retired = journal.retired + active)
        }
    }

    override suspend fun retiredTransfers(accountKeyId: String): Set<MigrationRecoveryTransfer> =
        readJournal(accountKeyId).retired.mapNotNull { it.transfer }.toSet()

    override suspend fun eraseAccountRecovery(accountKeyId: String) = updates.withLock {
        preferenceHolder().putStringWithRollback(preference(accountKeyId).key, null)
    }

    private suspend fun readJournal(accountKeyId: String): RecoveryJournal =
        preference(accountKeyId).getValue(preferenceHolder()).decodeJournal()

    private suspend fun updateJournal(accountKeyId: String, update: (RecoveryJournal) -> RecoveryJournal) {
        updates.withLock {
            val current = readJournal(accountKeyId)
            val next = update(current)
            if (next != current) {
                val encoded = if (next.retired.isEmpty()) {
                    next.active?.let { Json.encodeToString(it) }
                } else {
                    Json.encodeToString(next)
                }
                preferenceHolder().putStringWithRollback(preference(accountKeyId).key, encoded)
            }
        }
    }

    private fun preference(accountUuid: String) =
        StringPreferenceDefault(PreferenceKey("pending_migration_tor_failure_$accountUuid"), "")
}

@Serializable
private data class RecoveryJournal(
    val active: MigrationBroadcastRecovery?,
    val retired: List<MigrationBroadcastRecovery> = emptyList(),
)

private fun String.decodeJournal(): RecoveryJournal =
    when (this) {
        "", "false" -> RecoveryJournal(active = null)
        "true" -> RecoveryJournal(active = MigrationBroadcastRecovery.legacy)
        else -> try {
            Json.decodeFromString<RecoveryJournal>(this)
        } catch (_: SerializationException) {
            RecoveryJournal(active = try {
                Json.decodeFromString<MigrationBroadcastRecovery>(this)
            } catch (_: SerializationException) {
                MigrationBroadcastRecovery.legacy
            })
        }
    }
