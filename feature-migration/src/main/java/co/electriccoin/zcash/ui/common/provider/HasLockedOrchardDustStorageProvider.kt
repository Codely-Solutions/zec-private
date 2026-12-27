package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** A legacy preference records a prior lock, without identifying its notes or amount. */
interface HasLockedOrchardDustStorageProvider {
    fun observe(accountKey: String): Flow<Boolean>
}

class HasLockedOrchardDustStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
) : HasLockedOrchardDustStorageProvider {
    override fun observe(accountKey: String): Flow<Boolean> = flow {
        val key = PreferenceKey("has_locked_orchard_dust_$accountKey")
        val record = BooleanPreferenceDefault(key = key, defaultValue = false)
        emitAll(record.observe(preferenceHolder()))
    }
}
