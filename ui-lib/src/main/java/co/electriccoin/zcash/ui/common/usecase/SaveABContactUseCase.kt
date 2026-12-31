package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.datasource.DuplicateContactRecipient
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.ContactMutationExpired
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import co.electriccoin.zcash.ui.screen.contact.ContactSaveOrigin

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
    @Suppress("ReturnCount") // Refusal exits precede all persistence and navigation.
    suspend operator fun invoke(
        name: String,
        address: String,
        chain: String?,
        origin: ContactSaveOrigin? = null,
    ): ABContactSaveResult {
        if (origin?.permits() == false) return ABContactSaveResult.ActionEnded
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ABContactSaveResult.GiftCardLinkRefused
        val validation = synchronizerProvider.checkSubmittedContactAddress(address, chain)
        if (origin?.permits() == false) return ABContactSaveResult.ActionEnded
        val receivingAddress = validation.getOrElse { return ABContactSaveResult.StorageFailure }
            ?: return ABContactSaveResult.InvalidAddress
        return persistABContact(navigationRouter, origin) { canWrite ->
            addressBookRepository.saveContact(
                name = name,
                address = receivingAddress,
                chain = chain,
                canWrite = canWrite,
            )
        }
    }
}

/** What [SaveABContactUseCase] or [UpdateABContactUseCase] did with a contact. */
sealed interface ABContactSaveResult {
    data object DuplicateRecipient : ABContactSaveResult

    data object InvalidAddress : ABContactSaveResult

    data object StorageFailure : ABContactSaveResult

    data object ActionEnded : ABContactSaveResult

    /** The contact was saved. Its originating screen can close if it is still current. */
    data object Saved : ABContactSaveResult

    /**
     * The address is, or may contain, a gift card link or key, which carries the card's spending key: nothing was
     * saved, and the screen stays.
     */
    data object GiftCardLinkRefused : ABContactSaveResult
}

internal suspend fun SynchronizerProvider.checkSubmittedContactAddress(
    address: String,
    chain: String?,
): Result<String?> =
    runCatchingWhileActive {
        val trimmed = address.trim()
        when {
            trimmed.isEmpty() -> null
            chain == null -> validatedNativeContactAddress(trimmed)
            else -> validatedSwapContactAddress(trimmed, chain)
        }
    }

internal inline fun persistABContact(
    navigationRouter: NavigationRouter,
    origin: ContactSaveOrigin? = null,
    persist: (() -> Boolean) -> Unit,
): ABContactSaveResult {
    val canWrite = origin?.permits ?: { true }
    if (!canWrite()) return ABContactSaveResult.ActionEnded
    val failure = runCatchingRecoverable { persist(canWrite) }.exceptionOrNull()
    return when {
        failure is ContactMutationExpired -> ABContactSaveResult.ActionEnded
        failure != null && !canWrite() -> ABContactSaveResult.ActionEnded
        failure is DuplicateContactRecipient -> ABContactSaveResult.DuplicateRecipient
        failure != null -> ABContactSaveResult.StorageFailure
        else -> {
            if (origin == null) {
                navigationRouter.back()
            } else if (canWrite()) {
                navigationRouter.navigateFromVisit(origin.entryId, canWrite) { NavigationCommand.Back }
            }
            ABContactSaveResult.Saved
        }
    }
}
