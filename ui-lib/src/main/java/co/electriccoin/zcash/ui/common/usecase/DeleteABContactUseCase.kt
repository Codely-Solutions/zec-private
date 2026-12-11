package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact

class DeleteABContactUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val contactAccess: ContactMutationAccess,
) {
    suspend operator fun invoke(
        contact: EnhancedABContact,
        sourceEntryId: String? = null,
        displayedPermit: () -> Boolean = { true },
    ): ABContactSaveResult {
        val mutation = contactAccess.capture(sourceEntryId, displayedPermit) ?: return ABContactSaveResult.ActionEnded
        return persistABContact(mutation) { addressBookRepository.deleteContact(contact, mutation.permits) }
    }
}
