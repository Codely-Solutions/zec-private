package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

interface SelectedAccountUUIDProvider {
    val uuid: Flow<AccountUuid?>
    val revision: Long get() = 0
    val revisions: Flow<Long> get() = kotlinx.coroutines.flow.flowOf(revision)

    val selectionWritePending: Boolean get() = false

    suspend fun getUUID(): AccountUuid?

    suspend fun setUUID(uuid: AccountUuid)

    suspend fun setUUIDIfAllowed(uuid: AccountUuid, canCommit: () -> Boolean): Long? = null

    suspend fun clearIfSelected(deleted: AccountUuid)
}

class SelectedAccountUUIDProviderImpl(
    private val encryptedPreferenceProvider: EncryptedPreferenceProvider
) : SelectedAccountUUIDProvider {
    private val default = SelectedAccountUUIDPreferenceDefault()
    private val changes = MutableStateFlow(0L)
    private val selectionWrites = Mutex()
    override val revision get() = changes.value
    override val revisions: Flow<Long> get() = changes
    override val selectionWritePending get() = revision % 2L != 0L

    override val uuid: Flow<AccountUuid?> =
        flow {
            emitAll(default.observe(encryptedPreferenceProvider()))
        }

    override suspend fun getUUID(): AccountUuid? = default.getValue(encryptedPreferenceProvider())

    override suspend fun setUUID(uuid: AccountUuid) = writeSelection(uuid)

    override suspend fun setUUIDIfAllowed(uuid: AccountUuid, canCommit: () -> Boolean): Long? =
        selectionWrites.withLock {
            if (!canCommit()) return@withLock null
            var admitted = false
            val committed = try {
                default.putValueIfAllowed(encryptedPreferenceProvider(), uuid) {
                    if (canCommit()) {
                        changes.update { it + 1 }
                        admitted = true
                    }
                    admitted
                }
            } finally {
                if (admitted) changes.update { it + 1 }
            }
            revision.takeIf { committed }
        }

    override suspend fun clearIfSelected(deleted: AccountUuid) = writeSelection(null, expected = deleted)

    private suspend fun writeSelection(uuid: AccountUuid?, expected: AccountUuid? = null) = selectionWrites.withLock {
        if (expected != null && getUUID() != expected) return@withLock
        changes.update { it + 1 }
        try {
            default.putValue(encryptedPreferenceProvider(), uuid)
        } finally {
            changes.update { it + 1 }
        }
    }
}

private class SelectedAccountUUIDPreferenceDefault : PreferenceDefault<AccountUuid?> {
    override val key: PreferenceKey = PreferenceKey("selected_account_uuid")

    override suspend fun getValue(preferenceProvider: PreferenceProvider) =
        preferenceProvider.getString(key)?.decode()?.let { AccountUuid.new(it) }

    override suspend fun putValue(
        preferenceProvider: PreferenceProvider,
        newValue: AccountUuid?
    ) = preferenceProvider.putString(key, newValue?.value?.encode())

    suspend fun putValueIfAllowed(preferences: PreferenceProvider, uuid: AccountUuid, canCommit: () -> Boolean) =
        preferences.putStringWithRollbackIfAllowed(key, uuid.value.encode(), canCommit)

    @OptIn(ExperimentalEncodingApi::class)
    private fun ByteArray.encode() = Base64.encode(this)

    @OptIn(ExperimentalEncodingApi::class)
    private fun String?.decode() =
        if (this != null) {
            Base64.decode(this)
        } else {
            null
        }
}
