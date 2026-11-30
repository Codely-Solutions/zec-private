package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.preference.model.entry.TimestampPreferenceDefault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * Wallet-global timestamp for observed sync activity and completed scheduled crossings.
 * The migration driver uses it to enforce the quiet period across callers and accounts.
 *
 * Key: `"last_network_activity_epoch"` — backed by regular (non-encrypted) app storage.
 */
interface LastNetworkActivityStorageProvider {
    /** Latest observation in this process, available without suspending after a status sample. */
    val latestObserved: Instant?

    /** Writes the current epoch as the last-seen network activity timestamp. */
    suspend fun stampNow()

    /** Records this observation only if its original sync still owns the commit. */
    suspend fun stamp(observedAt: Instant, canCommit: () -> Boolean): Boolean

    /** Returns the last-stamped instant, or `null` when never written. */
    suspend fun get(): Instant?
}

class LastNetworkActivityStorageProviderImpl(
    private val preferenceHolder: StandardPreferenceProvider,
) : LastNetworkActivityStorageProvider {
    private val default = TimestampPreferenceDefault(PreferenceKey("last_network_activity_epoch"))

    private val writeLock = Mutex()

    @Volatile
    override var latestObserved: Instant? = null
        private set

    override suspend fun stampNow() {
        stamp(Instant.now()) { true }
    }

    @Suppress("TooGenericExceptionCaught") // Retain the local observation if Android storage cannot open.
    override suspend fun stamp(observedAt: Instant, canCommit: () -> Boolean): Boolean = writeLock.withLock {
        val observed = maxOf(observedAt, latestObserved ?: observedAt)
        val admit = {
            // Keep the local quiet window if the admitted durable write fails.
            canCommit().also { if (it) latestObserved = observed }
        }
        val preferences = try {
            preferenceHolder()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            admit()
            throw e
        }
        preferences.putLongIfAllowed(default.key, observed.toEpochMilli(), admit)
    }

    override suspend fun get(): Instant? =
        latestObserved ?: default.getValue(preferenceHolder()).let { persisted -> latestObserved ?: persisted }
}

internal suspend fun LastNetworkActivityStorageProvider.stampWalletSync(
    walletAccess: WalletWriteAccess,
    wallet: Long,
    observedAt: Instant,
    isStillCurrent: () -> Boolean,
): Boolean = walletAccess.write(wallet) {
    isStillCurrent() && stamp(observedAt) { walletAccess.permits(wallet) && isStillCurrent() }
} == true
