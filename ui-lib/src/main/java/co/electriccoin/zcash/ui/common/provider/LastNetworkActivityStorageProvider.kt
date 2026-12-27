package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.preference.model.entry.TimestampPreferenceDefault
import java.time.Instant

/** Wallet-wide quiet gap shared by sync and migration drivers, including after process restarts. */
interface LastNetworkActivityStorageProvider {
    /** Protect the current process even while a foreground sync waits for the drive lock. */
    fun rememberSync()

    /** A crossing reservation must never mask a newer sync before a submission or retry. */
    val latestSync: Instant?

    /** Writes the current epoch as the last-seen network activity timestamp. */
    suspend fun stampNow()

    /** Record the latest plausible crossing time independently of concurrent sync stamps. */
    suspend fun recordCrossing(at: Instant)

    /** The quiet gap starts at the later of sync and actual or reserved crossing time. */
    suspend fun get(): Instant?
}

class LastNetworkActivityStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
) : LastNetworkActivityStorageProvider {
    private val default = TimestampPreferenceDefault(PreferenceKey("last_network_activity_epoch"))

    private val crossing = TimestampPreferenceDefault(PreferenceKey("migration_crossing_epoch"))
    @Volatile override var latestSync: Instant? = null
        private set

    override fun rememberSync() {
        latestSync = Instant.now()
    }

    override suspend fun stampNow() {
        val now = Instant.now()
        latestSync = now
        default.putValue(preferenceHolder(), now)
    }

    override suspend fun recordCrossing(at: Instant) {
        crossing.putValue(preferenceHolder(), at)
    }

    override suspend fun get(): Instant? {
        val prefs = preferenceHolder()
        return listOfNotNull(default.getValue(prefs), crossing.getValue(prefs), latestSync).maxOrNull()
    }
}
