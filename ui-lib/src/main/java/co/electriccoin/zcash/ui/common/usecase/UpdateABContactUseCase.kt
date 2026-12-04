package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact

/**
 * Updates a contact and goes back.
 *
 * Refuses, independently of the screen's validation, an address that is or may contain a gift card link or key: it
 * then returns [ABContactSaveResult.GiftCardLinkRefused] without saving anything or navigating, so that a screen whose
 * validation has not caught up with a pasted link yet can show why.
 */
class UpdateABContactUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val navigationRouter: NavigationRouter,
    private val synchronizerProvider: SynchronizerProvider,
) {
    suspend operator fun invoke(
        contact: EnhancedABContact,
        name: String,
        address: String,
        chain: String?,
    ): ABContactSaveResult = submitContact(
        draft = ContactDraft(name, address, chain),
        synchronizerProvider = synchronizerProvider,
        navigationRouter = navigationRouter,
        original = contact.contact,
    ) { accepted ->
        addressBookRepository.updateContact(
            contact = contact,
            name = accepted.name,
            address = accepted.address,
            chain = accepted.chain,
        )
    }
}
