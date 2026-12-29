package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.model.NetworkDimension
import co.electriccoin.zcash.ui.common.model.PublicPayment
import co.electriccoin.zcash.ui.common.model.plainPqPayment
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.zecdev.zip321.ZIP321
import org.zecdev.zip321.model.PaymentRequest
import org.zecdev.zip321.parser.ParserContext

class Zip321ParseUriValidationUseCase(
    private val synchronizerProvider: SynchronizerProvider
) {
    suspend operator fun invoke(zip321Uri: String) = validateZip321Uri(zip321Uri)

    private suspend fun validateZip321Uri(zip321Uri: String): Zip321ParseUriValidation {
        val synchronizer = synchronizerProvider.getSynchronizer()

        val paymentRequest =
            withContext(Dispatchers.Default) {
                runCatchingRecoverable {
                    // ZIP 321 1.0.2 rejects some SDK-issued addresses by length.
                    // Strip the scheme only for a bare address, never discard request fields.
                    val bare = addressOnly.matchEntire(zip321Uri)?.groupValues?.get(1)
                    if (bare != null && synchronizer.validateAddress(bare) is AddressType.Valid) {
                        return@withContext Zip321ParseUriValidation.SingleAddress(bare)
                    }
                    synchronizer.plainPqPayment(zip321Uri)?.let {
                        return@withContext Zip321ParseUriValidation.Valid.publicPayment(zip321Uri, it)
                    }
                    ZIP321.request(
                        uriString = zip321Uri,
                        context =
                            when (VersionInfo.NETWORK_DIMENSION) {
                                NetworkDimension.MAINNET -> ParserContext.MAINNET
                                NetworkDimension.TESTNET -> ParserContext.TESTNET
                            },
                        validatingRecipients = { address -> validateRecipientBlocking(address, synchronizer) }
                    )
                }.onFailure {
                    Twig.debug { "Not valid Zip321 URI scanned" }
                }.getOrElse {
                    false
                }
            }

        return when (paymentRequest) {
            is Zip321ParseUriValidation -> paymentRequest
            is ZIP321.ParserResult.Request -> {
                if (paymentRequest.paymentRequest.supportsDraft(synchronizer)) {
                    Zip321ParseUriValidation.Valid(zip321Uri, paymentRequest.paymentRequest)
                } else {
                    Zip321ParseUriValidation.Invalid
                }
            }

            is ZIP321.ParserResult.SingleAddress -> {
                Zip321ParseUriValidation.SingleAddress(paymentRequest.singleRecipient.value)
            }

            else -> {
                Zip321ParseUriValidation.Invalid
            }
        }
    }

    /**
     * Zip321's `validatingRecipients` callback is synchronous, so this bridges into the suspend
     * [Synchronizer.validateAddress] via a bounded `runBlocking`: the call is a light, non-suspending
     * JNI parse under the hood, and this already executes on [Dispatchers.Default], never Main.
     */
    private fun validateRecipientBlocking(
        address: String,
        synchronizer: Synchronizer
    ): Boolean =
        runBlocking {
            synchronizer.validateAddress(address).let { validation ->
                when (validation) {
                    is AddressType.Invalid -> {
                        Twig.debug { "Invalid payment request recipient" }
                        false
                    }

                    else -> {
                        validation is AddressType.Valid
                    }
                }
            }
        }

    sealed class Zip321ParseUriValidation {
        class Valid private constructor(
            val zip321Uri: String,
            private val payment: PaymentRequest?,
            private val publicPayment: PublicPayment?,
        ) : Zip321ParseUriValidation() {
            constructor(uri: String, payment: PaymentRequest) : this(uri, payment, null)

            val isSingle get() = publicPayment != null || payment?.payments?.size == 1
            val recipient get() = publicPayment?.address
                ?: checkNotNull(payment).payments.single().recipientAddress.value
            val amount get() = publicPayment?.amount
                ?: payment?.payments?.single()?.nonNegativeAmount?.toZecValueString()?.toBigDecimal()

            internal fun editableDraft() = publicPayment?.let {
                PrefillSendData.All(amount = it.zatoshi, address = it.address, fee = null, memos = null)
            } ?: checkNotNull(payment).editableDraft()

            internal companion object {
                fun publicPayment(uri: String, payment: PublicPayment) = Valid(uri, null, payment)
            }
        }

        data class SingleAddress(
            val address: String
        ) : Zip321ParseUriValidation()

        data object Invalid : Zip321ParseUriValidation()
    }
}

private suspend fun PaymentRequest.supportsDraft(sdk: Synchronizer): Boolean {
    val item = payments.singleOrNull() ?: return false
    if (item.nonNegativeAmount != null || item.memo == null) return true
    return runCatchingRecoverable {
        item.memo?.data?.decodeToString(throwOnInvalidSequence = true)
        sdk.canReceiveMemo(item.recipientAddress.value)
    }.getOrDefault(false)
}

private val addressOnly = Regex("zcash:([a-zA-Z0-9]+)")
