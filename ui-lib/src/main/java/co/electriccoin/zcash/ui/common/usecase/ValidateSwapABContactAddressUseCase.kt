package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.matchesSuiRecipient
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest

class ValidateSwapABContactAddressUseCase(
    private val addressBookRepository: AddressBookRepository,
    private val synchronizerProvider: SynchronizerProvider,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun observe(
        address: Flow<String>,
        blockchain: Flow<SwapBlockchain?>,
        exclude: Flow<EnhancedABContact?> = flowOf(null),
    ): Flow<ContactAddressValidationResult?> =
        combine(address, blockchain, exclude, ::ValidationInput).flatMapLatest { (text, network, original) ->
            when {
                text.isEmpty() -> flowOf(null)
                network?.chainTicker.equals("zec", ignoreCase = true) ->
                    synchronizerProvider.synchronizer.mapLatest { invoke(text, network, original) }
                else -> flow { emit(invoke(text, network, original)) }
            }
        }

    suspend operator fun invoke(
        address: String,
        blockchain: SwapBlockchain?,
        exclude: EnhancedABContact? = null
    ): ContactAddressValidationResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ContactAddressValidationResult.GiftCardLink
        val ticker = blockchain?.chainTicker
        val validation = ticker?.let {
            runCatchingRecoverable { synchronizerProvider.validatedSwapContactAddress(address, it) }
        }
        val parsed = validation?.getOrNull()
        return when {
            validation?.isFailure == true -> ContactAddressValidationResult.Unavailable

            parsed == null -> ContactAddressValidationResult.Invalid

            exclude?.contact?.matchesSuiRecipient(parsed, ticker) == true -> ContactAddressValidationResult.Valid

            addressBookRepository.contacts
                .filterNotNull()
                .first()
                .any { candidate ->
                    candidate != exclude && (
                        candidate.contact.matchesSuiRecipient(parsed, ticker) ||
                            candidate.blockchain?.chainTicker.equals(ticker, ignoreCase = true) &&
                            candidate.address == parsed
                    )
                } -> ContactAddressValidationResult.NotUnique

            else -> ContactAddressValidationResult.Valid
        }
    }

    private data class ValidationInput(
        val address: String,
        val blockchain: SwapBlockchain?,
        val exclude: EnhancedABContact?,
    )
}

internal suspend fun SynchronizerProvider.validatedSwapContactAddress(address: String, chain: String): String? {
    val parsed = validateSwapRecipient(address, chain, allowPaymentAmount = false).input?.address ?: return null
    return if (chain.equals("zec", ignoreCase = true)) {
        val engine = checkNotNull(synchronizer.value) { "Wallet address validation is unavailable" }
        val valid = !engine.validateAddress(parsed).isNotValid
        check(isCurrentSynchronizer(engine)) { "Wallet address validation changed during the check" }
        parsed.takeIf { valid }
    } else {
        parsed
    }
}
