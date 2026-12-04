package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.observeDisplayContact

class ObserveContactByAddressUseCase(
    private val addressBookRepository: AddressBookRepository
) {
    operator fun invoke(address: String) = addressBookRepository.observeContactByAddress(address)

    internal fun forDisplay(address: String) = addressBookRepository.observeDisplayContact(address)
}
