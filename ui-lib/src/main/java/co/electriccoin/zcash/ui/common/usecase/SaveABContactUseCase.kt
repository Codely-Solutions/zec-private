package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.ConflictingContactException
import co.electriccoin.zcash.ui.common.datasource.ConflictingContactField
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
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
    private val synchronizerProvider: SynchronizerProvider,
) {
    suspend operator fun invoke(
        name: String,
        address: String,
        chain: String?,
    ): ABContactSaveResult = submitContact(
        draft = ContactDraft(name, address, chain),
        synchronizerProvider = synchronizerProvider,
        navigationRouter = navigationRouter,
    ) { accepted ->
        addressBookRepository.saveContact(name = accepted.name, address = accepted.address, chain = accepted.chain)
    }
}

/** What [SaveABContactUseCase] or [UpdateABContactUseCase] did with a contact. */
sealed interface ABContactSaveResult {
    data object InvalidAddress : ABContactSaveResult

    data object InvalidName : ABContactSaveResult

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

internal data class ContactDraft(val name: String, val address: String, val chain: String?)

internal suspend fun submitContact(
    draft: ContactDraft,
    synchronizerProvider: SynchronizerProvider,
    navigationRouter: NavigationRouter,
    original: AddressBookContact? = null,
    persist: suspend (ContactDraft) -> Unit,
): ABContactSaveResult {
    val name = draft.name.trim()
    val address = draft.address.trim()
    return when {
        GiftCardSecretDetector.mayContainGiftCardSecret(address) -> ABContactSaveResult.GiftCardLinkRefused
        name.length !in 1..CONTACT_NAME_MAX_LENGTH -> ABContactSaveResult.InvalidName
        address.isEmpty() -> ABContactSaveResult.InvalidAddress
        else -> {
            runCatchingRecoverable {
                if (draft.chain == null) {
                    address.takeUnless { synchronizerProvider.getSynchronizer().validateAddress(it).isNotValid }
                } else {
                    validateSwapRecipient(address, draft.chain, allowPaymentAmount = false)
                        .takeIf { it.isValid }?.input?.address
                }
            }.fold(
                onSuccess = { checked ->
                    if (checked == null) {
                        ABContactSaveResult.InvalidAddress
                    } else {
                        val keepsOriginal = original != null && original.address == address &&
                            original.chain.equals(draft.chain, ignoreCase = true)
                        persistABContact(navigationRouter) {
                            persist(draft.copy(name = name, address = if (keepsOriginal) address else checked))
                        }
                    }
                },
                onFailure = { ABContactSaveResult.StorageFailure },
            )
        }
    }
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
