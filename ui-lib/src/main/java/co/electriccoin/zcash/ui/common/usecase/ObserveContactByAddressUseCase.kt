package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.isZcashContact
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** A null lookup is pending or ambiguous. Only a completed lookup can establish that an address is new. */
internal data class ContactLookup(val match: EnhancedABContact?)

internal fun AddressBookRepository.lookupContact(address: String) =
    contacts.map { rows ->
        rows?.let {
            val matches = it.filter { entry -> entry.address == address && entry.contact.isZcashContact }
            if (matches.size > 1) null else ContactLookup(matches.singleOrNull())
        }
    }.onStart { emit(null) }.distinctUntilChanged()

class ObserveContactByAddressUseCase(
    private val addressBookRepository: AddressBookRepository
) {
    internal operator fun invoke(address: String) = addressBookRepository.lookupContact(address)
}
