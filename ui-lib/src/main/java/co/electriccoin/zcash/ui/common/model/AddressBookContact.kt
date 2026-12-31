package co.electriccoin.zcash.ui.common.model

import java.security.MessageDigest
import kotlin.time.Instant

data class AddressBookContact(
    val name: String,
    val address: String,
    val lastUpdated: Instant,
    val chain: String?,
)

internal fun AddressBookContact.matchesSuiRecipient(otherAddress: String, otherChain: String?): Boolean =
    chain.equals("sui", ignoreCase = true) && otherChain.equals("sui", ignoreCase = true) &&
        RecipientAddressPolicy.normalize(address, "sui") == RecipientAddressPolicy.normalize(otherAddress, "sui")

/** Identifies the exact stored record without adding its display name to navigation state. */
internal val AddressBookContact.navigationIdentity: String
    get() {
        val chainPart = chain?.let { "1$it" } ?: "0"
        val record = listOf(name, address, lastUpdated.toString(), chainPart)
            .joinToString(separator = "") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(record.encodeToByteArray()).toHexString()
    }

internal const val CONTACT_NAME_MAX_LENGTH = 32

internal val AddressBookContact.isZcashContact: Boolean
    get() = chain == null || chain.equals("zec", ignoreCase = true)

internal fun AddressBookContact.matchesRecipient(otherAddress: String, otherChain: String?): Boolean {
    val network = chain?.lowercase() ?: "zec"
    if (!network.equals(otherChain ?: "zec", ignoreCase = true)) return false
    return when {
        network == "sui" -> matchesSuiRecipient(otherAddress, otherChain)
        RecipientAddressPolicy.isEvmNetwork(network) -> address.equals(otherAddress, ignoreCase = true)
        else -> address == otherAddress
    }
}
