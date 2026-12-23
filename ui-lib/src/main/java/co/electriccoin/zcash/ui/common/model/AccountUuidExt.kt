package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.ext.toHex
import cash.z.ecc.android.sdk.model.AccountUuid
import java.security.MessageDigest

/**
 * Stable hex-string form of this account's UUID, suitable for use as a per-account storage key
 * suffix (e.g. `PreferenceKey("some_flag_${accountUuid.toStorageKeyId()}")`). [AccountUuid] doesn't
 * override [Any.toString], so its default `data class` form (`AccountUuid(value=[B@...)`) is
 * neither stable nor human-usable as a key — this is the one to use instead for that purpose.
 *
 * Not the canonical dashed-UUID string form some external APIs need — see
 * `AccountUuid.toCanonicalUuidString()` (voting) for that.
 */
fun AccountUuid.toStorageKeyId(): String = value.toHex()

/** PendingIntent ignores extras. Keep account identity in the action and notification tag. */
fun migrationReminderTag(accountKeyId: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(accountKeyId.toByteArray())
    return "migration." + digest.joinToString("") { "%02x".format(it) }
}

/** Retained for legacy integer IDs. Different accounts can have the same offset. */
fun accountIdOffset(accountKeyId: String): Int = accountKeyId.hashCode() and ACCOUNT_ID_OFFSET_MASK

const val ACCOUNT_ID_OFFSET_MASK = 0xFFFF

fun canRetireLegacyReminder(account: String, known: Collection<String>, active: Collection<String>): Boolean =
    known.isNotEmpty() && (known + active).none { it != account && accountIdOffset(it) == accountIdOffset(account) }
