package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Instant

internal data class WalletBackupReminder(val count: Int, val timestamp: Instant?)

class WalletBackupReminderStore(
    private val preferences: EncryptedPreferenceProvider,
    private val legacyCount: WalletBackupRemindMeCountStorageProvider,
    private val legacyTimestamp: WalletBackupRemindMeTimestampStorageProvider,
) {
    internal fun observe(): Flow<WalletBackupReminder> = flow {
        emitAll(preferences().observe(REMINDER_KEY).map(::read))
    }

    internal suspend fun confirm(permits: () -> Boolean): Boolean =
        preferences().putStringWithRollbackIfAllowed(BACKUP_FLAG, true.toString(), permits)

    internal suspend fun postpone(saveConsent: Boolean, now: Instant, permits: () -> Boolean): Boolean {
        val prefs = preferences()
        if (prefs.getString(BACKUP_FLAG) == true.toString()) return false
        val previous = read(prefs.getString(REMINDER_KEY))
        val nextCount = previous.count.coerceIn(0, Int.MAX_VALUE - 1) + 1
        val values = buildMap {
            put(REMINDER_KEY, "$nextCount:${now.toEpochMilli()}")
            if (saveConsent) put(WALLET_BACKUP_CONSENT_KEY, true.toString())
        }
        return prefs.putStringsWithRollbackIfAllowed(values, permits)
    }

    private suspend fun read(value: String?): WalletBackupReminder {
        val stored = value?.let(::decode)
        return stored ?: WalletBackupReminder(legacyCount.get(), legacyTimestamp.get())
    }

    private fun decode(value: String): WalletBackupReminder? {
        val count = value.substringBefore(':').toIntOrNull()
        val millis = value.substringAfter(':', missingDelimiterValue = "").toLongOrNull()
        return if (count != null && millis != null) WalletBackupReminder(count, Instant.ofEpochMilli(millis)) else null
    }

    private companion object {
        val REMINDER_KEY = PreferenceKey("wallet_backup_reminder")
    }
}
