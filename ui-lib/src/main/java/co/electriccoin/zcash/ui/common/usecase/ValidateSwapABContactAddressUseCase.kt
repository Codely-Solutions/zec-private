package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.matchesRecipient
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

class ValidateSwapABContactAddressUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val synchronizerProvider: SynchronizerProvider,
) {
    suspend operator fun invoke(
        address: String,
        blockchain: SwapBlockchain?,
        exclude: EnhancedABContact? = null
    ): ContactAddressValidationResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ContactAddressValidationResult.GiftCardLink
        val ticker = blockchain?.chainTicker
        val normalized = ticker?.let { synchronizerProvider.validatedSwapContactAddress(address, it) }
        val keepsOriginal = exclude?.contact?.let { original ->
            original.matchesRecipient(address.trim(), ticker) ||
                (normalized != null && original.matchesRecipient(normalized, ticker))
        } == true
        return when {
            ticker == null || normalized == null -> ContactAddressValidationResult.Invalid

            keepsOriginal -> ContactAddressValidationResult.Valid

            addressBookRepository.contacts
                .filterNotNull()
                .first()
                .any {
                    it != exclude && it.contact.matchesRecipient(normalized, ticker)
                } -> ContactAddressValidationResult.NotUnique

            else -> ContactAddressValidationResult.Valid
        }
    }
}

internal suspend fun SynchronizerProvider.validatedSwapContactAddress(address: String, chain: String): String? {
    val recipient = validateSwapRecipient(address, chain, allowPaymentAmount = false)
    val parsed = recipient.input?.address ?: return null
    return parsed.takeUnless {
        chain.equals("zec", ignoreCase = true) && getSynchronizer().validateAddress(it).isNotValid
    }
}
