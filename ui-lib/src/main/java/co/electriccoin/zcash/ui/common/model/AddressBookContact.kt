package co.electriccoin.zcash.ui.common.model

import java.security.MessageDigest
import kotlin.time.Instant

data class AddressBookContact(
    val name: String,
    val address: String,
    val lastUpdated: Instant,
    val chain: String?,
)

internal fun AddressBookContact.matchesRecipient(otherAddress: String, otherChain: String?): Boolean {
    if (!chain.equals(otherChain, ignoreCase = true)) return false
    return if (chain.equals("sui", ignoreCase = true)) {
        RecipientAddressPolicy.normalize(address, "sui") == RecipientAddressPolicy.normalize(otherAddress, "sui")
    } else {
        address == otherAddress
    }
}

/** Identifies the exact stored record without adding its display name to navigation state. */
internal val AddressBookContact.navigationIdentity: String
    get() {
        val chainPart = chain?.let { "1$it" } ?: "0"
        val record = listOf(name, address, lastUpdated.toString(), chainPart)
            .joinToString(separator = "") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(record.encodeToByteArray()).toHexString()
    }
