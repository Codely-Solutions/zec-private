package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.screen.contact.ContactSaveOrigin

class DeleteABContactUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val navigationRouter: NavigationRouter
) {
    suspend operator fun invoke(
        contact: EnhancedABContact,
        origin: ContactSaveOrigin? = null,
    ): ABContactSaveResult =
        persistABContact(navigationRouter, origin) { canWrite ->
            addressBookRepository.deleteContact(contact, canWrite)
        }
}
