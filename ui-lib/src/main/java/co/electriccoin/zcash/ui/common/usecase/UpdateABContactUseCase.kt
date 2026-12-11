package co.electriccoin.zcash.ui.common.usecase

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
    private val contactAccess: ContactMutationAccess,
    private val synchronizerProvider: SynchronizerProvider,
) {
    suspend operator fun invoke(
        contact: EnhancedABContact,
        name: String,
        address: String,
        chain: String?,
        sourceEntryId: String? = null,
        displayedPermit: () -> Boolean = { true },
    ): ABContactSaveResult {
        val mutation = contactAccess.capture(sourceEntryId, displayedPermit) ?: return ABContactSaveResult.ActionEnded
        return submitContact(ContactDraft(name, address, chain), synchronizerProvider, mutation, contact.contact) {
            addressBookRepository.updateContact(contact, it.name, it.address, it.chain, mutation.permits)
        }
    }
}
