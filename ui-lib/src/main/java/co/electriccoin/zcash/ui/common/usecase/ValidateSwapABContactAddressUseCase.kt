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
    return if (chain.equals("zec", ignoreCase = true)) validatedNativeContactAddress(parsed) else parsed
}

internal suspend fun SynchronizerProvider.validatedNativeContactAddress(address: String): String? {
    val engine = checkNotNull(synchronizer.value) { "Wallet address validation is unavailable" }
    check(isCurrentEngine(engine)) { "Wallet address validation is unavailable" }
    val valid = !engine.validateAddress(address).isNotValid
    check(isCurrentEngine(engine)) { "Wallet address validation changed during the check" }
    return address.takeIf { valid }
}
