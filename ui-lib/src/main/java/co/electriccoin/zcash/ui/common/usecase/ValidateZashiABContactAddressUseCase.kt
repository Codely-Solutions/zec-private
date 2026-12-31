package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.isZcashContact
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest

class ValidateZashiABContactAddressUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val synchronizerProvider: SynchronizerProvider
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun observe(
        address: Flow<String>,
        exclude: Flow<EnhancedABContact?> = flowOf(null),
        requireOriginal: Boolean = false,
    ): Flow<Pair<String, ContactAddressValidationResult?>> =
        combine(address, exclude, ::Pair).flatMapLatest { (text, original) ->
            if (text.isEmpty() || (requireOriginal && original == null)) {
                flowOf(text to null)
            } else {
                synchronizerProvider.synchronizer.mapLatest { text to invoke(text, original) }
            }
        }

    suspend operator fun invoke(
        address: String,
        exclude: EnhancedABContact? = null
    ): ContactAddressValidationResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ContactAddressValidationResult.GiftCardLink
        val validation = runCatchingWhileActive { synchronizerProvider.validatedNativeContactAddress(address.trim()) }
        return when {
            validation.isFailure -> ContactAddressValidationResult.Unavailable

            validation.getOrNull() == null -> ContactAddressValidationResult.Invalid

            exclude?.contact?.isZcashContact == true && exclude.address == address.trim() ->
                ContactAddressValidationResult.Valid

            addressBookRepository.contacts
                .filterNotNull()
                .first()
                .filter { it.contact.isZcashContact }
                .filter {
                    if (exclude == null) true else it != exclude
                }.any { it.address == address.trim() } -> ContactAddressValidationResult.NotUnique

            else -> ContactAddressValidationResult.Valid
        }
    }
}

sealed interface ContactAddressValidationResult {
    data object Valid : ContactAddressValidationResult

    data object Invalid : ContactAddressValidationResult

    data object Unavailable : ContactAddressValidationResult

    data object NotUnique : ContactAddressValidationResult

    /**
     * The address is, or may contain, a gift card link or key. Such a link carries the card's spending key, so it must
     * never be saved as a contact: from there it would be sent to a swap provider, or leave the device with the
     * address book's backup.
     */
    data object GiftCardLink : ContactAddressValidationResult
}
