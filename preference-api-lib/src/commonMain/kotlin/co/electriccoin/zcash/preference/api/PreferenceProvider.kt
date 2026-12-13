package co.electriccoin.zcash.preference.api

import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow

@Suppress("TooManyFunctions") // Keep acknowledged string writes with the existing preference I/O contract.
interface PreferenceProvider {
    suspend fun hasKey(key: PreferenceKey): Boolean

    suspend fun putString(
        key: PreferenceKey,
        value: String?
    )

    /**
     * Writes a string and retains the previous visible value on failure. The default delegates to
     * [putString], so providers whose cache can publish before acknowledgement must override this.
     */
    suspend fun putStringWithRollback(key: PreferenceKey, value: String?) = putString(key, value)

    /** Acknowledge a write only if its owner still permits it at commit admission. */
    suspend fun putStringWithRollbackIfAllowed(key: PreferenceKey, value: String?, canCommit: () -> Boolean): Boolean {
        if (!canCommit()) return false
        putStringWithRollback(key, value)
        return true
    }

    /** Acknowledges one commit for all values and restores the previous visible values on failure. */
    suspend fun putStringsWithRollback(values: Map<PreferenceKey, String?>): Unit =
        throw UnsupportedOperationException("This preference provider does not support grouped writes")

    /** Acknowledges all values together while the original owner still permits the commit. */
    suspend fun putStringsWithRollbackIfAllowed(
        values: Map<PreferenceKey, String?>,
        canCommit: () -> Boolean,
    ): Boolean {
        if (!canCommit()) return false
        putStringsWithRollback(values)
        return true
    }

    suspend fun putStringSet(
        key: PreferenceKey,
        value: Set<String>?
    )

    /** Providers with deferred preparation check the owner again when their editor is ready to commit. */
    suspend fun putStringSetIfAllowed(key: PreferenceKey, value: Set<String>?, canCommit: () -> Boolean): Boolean {
        if (!canCommit()) return false
        putStringSet(key, value)
        return true
    }

    suspend fun putLong(
        key: PreferenceKey,
        value: Long?
    )

    /** Checks write ownership when the provider is ready to commit. */
    suspend fun putLongIfAllowed(key: PreferenceKey, value: Long?, canCommit: () -> Boolean): Boolean {
        if (!canCommit()) return false
        putLong(key, value)
        return true
    }

    suspend fun getLong(key: PreferenceKey): Long?

    suspend fun getString(key: PreferenceKey): String?

    /** Reads all requested values from the same preference state. */
    suspend fun getStringSnapshot(keys: Set<PreferenceKey>): Map<PreferenceKey, String?> =
        throw UnsupportedOperationException("This preference provider does not support grouped reads")

    suspend fun getStringSet(key: PreferenceKey): Set<String>?

    fun observe(key: PreferenceKey): Flow<String?>

    suspend fun remove(key: PreferenceKey)

    suspend fun clearPreferences(): Boolean
}
