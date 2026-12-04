package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.ConflictingContactException
import co.electriccoin.zcash.ui.common.datasource.ConflictingContactField
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector

/**
 * Saves a new contact and goes back.
 *
 * Refuses, independently of the screen's validation, an address that is or may contain a gift card link or key: it
 * then returns [ABContactSaveResult.GiftCardLinkRefused] without saving anything or navigating, so that a screen whose
 * validation has not caught up with a pasted link yet can show why.
 */
class SaveABContactUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val navigationRouter: NavigationRouter,
) {
    @Suppress("ReturnCount") // Refusal exits precede all persistence and navigation.
    suspend operator fun invoke(
        name: String,
        address: String,
        chain: String?,
    ): ABContactSaveResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ABContactSaveResult.GiftCardLinkRefused
        val recipient = chain?.let { validateSwapRecipient(address, it, allowPaymentAmount = false) }
        if (recipient != null && !recipient.isValid) return ABContactSaveResult.InvalidAddress
        val receivingAddress = recipient?.input?.address ?: address
        return persistABContact(navigationRouter) {
            addressBookRepository.saveContact(name = name, address = receivingAddress, chain = chain)
        }
    }
}

/** What [SaveABContactUseCase] or [UpdateABContactUseCase] did with a contact. */
sealed interface ABContactSaveResult {
    data object InvalidAddress : ABContactSaveResult

    data object StorageFailure : ABContactSaveResult

    data object DuplicateName : ABContactSaveResult

    data object DuplicateAddress : ABContactSaveResult

    /** The contact was saved, and the screen was left. */
    data object Saved : ABContactSaveResult

    /**
     * The address is, or may contain, a gift card link or key, which carries the card's spending key: nothing was
     * saved, and the screen stays.
     */
    data object GiftCardLinkRefused : ABContactSaveResult
}

internal inline fun persistABContact(navigationRouter: NavigationRouter, persist: () -> Unit): ABContactSaveResult =
    when (val failure = runCatchingRecoverable(persist).exceptionOrNull()) {
        null -> {
            navigationRouter.back()
            ABContactSaveResult.Saved
        }
        is ConflictingContactException -> when (failure.field) {
            ConflictingContactField.NAME -> ABContactSaveResult.DuplicateName
            ConflictingContactField.ADDRESS -> ABContactSaveResult.DuplicateAddress
        }
        else -> ABContactSaveResult.StorageFailure
    }
