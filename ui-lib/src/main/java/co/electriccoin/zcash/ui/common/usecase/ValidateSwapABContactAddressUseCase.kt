package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.matchesRecipient
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        requireOriginal: Boolean = false,
    ): Flow<ContactAddressValidationResult?> =
        combine(address, blockchain, exclude, ::ValidationInput).flatMapLatest { (text, network, original) ->
            when {
                text.isEmpty() || (requireOriginal && original == null) -> flowOf(null)
                network?.chainTicker.equals("zec", ignoreCase = true) ->
                    synchronizerProvider.synchronizer.mapLatest { invoke(text, network, original) }
                network == null && !GiftCardSecretDetector.mayContainGiftCardSecret(text) -> flowOf(null)
                else -> flow { emit(invoke(text, network, original)) }
            }
        }

    private data class ValidationInput(
        val address: String,
        val blockchain: SwapBlockchain?,
        val original: EnhancedABContact?,
    )

    suspend operator fun invoke(
        address: String,
        blockchain: SwapBlockchain?,
        exclude: EnhancedABContact? = null
    ): ContactAddressValidationResult {
        if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) return ContactAddressValidationResult.GiftCardLink
        val ticker = blockchain?.chainTicker
        val validation = checkContactAddress {
            ticker?.let { synchronizerProvider.validatedSwapContactAddress(address, it) }
        }
        val normalized = validation.getOrNull()
        val keepsOriginal = exclude?.contact?.let { original ->
            original.matchesRecipient(address.trim(), ticker) ||
                (normalized != null && original.matchesRecipient(normalized, ticker))
        } == true
        return when {
            validation.isFailure -> ContactAddressValidationResult.Unavailable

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

internal suspend inline fun <T> checkContactAddress(check: () -> T): Result<T> =
    try {
        runCatchingRecoverable(check)
    } catch (failure: CancellationException) {
        // The SDK can interrupt its check while the contact form remains active.
        currentCoroutineContext().ensureActive()
        Result.failure(failure)
    }
