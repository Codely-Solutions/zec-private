package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

class ValidateSwapABContactAddressUseCase(
    private val addressBookRepository: AddressBookRepository,
) {
    suspend operator fun invoke(
        address: String,
        blockchain: SwapBlockchain?,
        exclude: EnhancedABContact? = null
    ): ContactAddressValidationResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ContactAddressValidationResult.GiftCardLink
        val ticker = blockchain?.chainTicker
        val recipient = ticker?.let { validateSwapRecipient(address, it, allowPaymentAmount = false) }
        val normalized = recipient?.input?.address
        val originalAddress = exclude?.address
        val originalChain = exclude?.contact?.chain
        val keepsOriginal = originalChain.equals(ticker, ignoreCase = true) &&
            (address.trim() == originalAddress || normalized == originalAddress)
        return when {
            ticker == null || recipient?.isValid != true || normalized == null -> ContactAddressValidationResult.Invalid

            keepsOriginal -> ContactAddressValidationResult.Valid

            addressBookRepository.contacts
                .filterNotNull()
                .first()
                .any {
                    it != exclude && it.address == normalized && it.contact.chain.equals(ticker, ignoreCase = true)
                } -> ContactAddressValidationResult.NotUnique

            else -> ContactAddressValidationResult.Valid
        }
    }
}
