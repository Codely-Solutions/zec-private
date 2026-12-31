package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.isZcashContact
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import kotlinx.coroutines.flow.map

class GetABContactsUseCase(
    private val addressBookRepository: AddressBookRepository
) {
    fun observe(zcashContactsOnly: Boolean) =
        addressBookRepository
            .contacts
            .map {
                it?.filter { contact -> !zcashContactsOnly || contact.contact.isZcashContact }
            }
}
