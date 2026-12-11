package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.matchesSuiRecipient
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import co.electriccoin.zcash.ui.screen.contact.ContactSaveOrigin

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
    @Suppress("ReturnCount") // Refusal exits precede all persistence and navigation.
    suspend operator fun invoke(
        contact: EnhancedABContact,
        name: String,
        address: String,
        chain: String?,
        origin: ContactSaveOrigin? = null,
    ): ABContactSaveResult {
        if (origin?.permits() == false) return ABContactSaveResult.ActionEnded
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ABContactSaveResult.GiftCardLinkRefused
        val keepsRecipient = contact.contact.matchesSuiRecipient(address.trim(), chain)
        val receivingAddress = if (keepsRecipient) {
            contact.address
        } else if (chain == null) {
            address
        } else {
            runCatchingRecoverable { synchronizerProvider.validatedSwapContactAddress(address, chain) }
                .getOrElse {
                    return if (origin?.permits() == false) {
                        ABContactSaveResult.ActionEnded
                    } else {
                        ABContactSaveResult.StorageFailure
                    }
                }
                ?: return ABContactSaveResult.InvalidAddress
        }
        return persistABContact(navigationRouter, origin) { canWrite ->
            addressBookRepository.updateContact(
                contact = contact,
                name = name,
                address = receivingAddress,
                chain = if (keepsRecipient) contact.contact.chain else chain,
                canWrite = canWrite,
            )
        }
    }
}
