package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import android.content.Context
import co.electriccoin.zcash.ui.screen.donation.DonationPreferences
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

class GetSwapStatusUseCase(
    private val metadataRepository: MetadataRepository,
    private val swapRepository: SwapRepository,
    context: Context? = null,
) {
    private val donationPreferences = context?.let(::DonationPreferences)
    suspend operator fun invoke(depositAddress: String) = observe(depositAddress).first { !it.isLoading }

    internal suspend fun refresh(tracked: TrackedSwap) =
        observeTracked { tracked }.first { !it.isLoading }

    fun observe(depositAddress: String): Flow<SwapQuoteStatusData> =
        observeTracked { metadataRepository.trackedSwap(depositAddress) }

    private fun observeTracked(resolve: suspend () -> TrackedSwap?): Flow<SwapQuoteStatusData> =
        channelFlow {
            val data = MutableStateFlow(SwapQuoteStatusData())

            launch {
                data.collect { send(it) }
            }

            launch {
                val tracked = resolve()
                val expectedMetadata = tracked?.saved

                if (expectedMetadata == null) {
                    data.update {
                        it.copy(
                            isLoading = false,
                            error = IllegalStateException("No metadata for deposit addr")
                        )
                    }
                    return@launch
                }

                data.update { it.copy(savedMetadata = expectedMetadata) }

                launch {
                    tracked.updates.collect { saved ->
                        data.update { if (tracked.current()) it.withCurrentSettlement(saved) else it }
                    }
                }
                poll(tracked, data)
            }

            awaitClose()
        }

    @Suppress("TooGenericExceptionCaught", "LoopWithTooManyJumpStatements")
    private suspend fun poll(tracked: TrackedSwap, data: MutableStateFlow<SwapQuoteStatusData>) {
        while (tracked.current()) {
            try {
                val result = swapRepository.checkSwapStatus(tracked.saved)
                if (!tracked.current()) break
                metadataRepository.updateSwap(tracked, result)
                if (!tracked.current()) break
                if (result.status == SwapStatus.SUCCESS) {
                    donationPreferences?.recordSuccessfulTransaction()
                }
                data.update { it.withReport(result) }
                if (result.status.isTerminal) {
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!tracked.current()) break
                data.update { it.copy(isLoading = false, error = e) }
            }
            delay(30.seconds)
        }
        if (!tracked.current()) {
            data.value = SwapQuoteStatusData(isLoading = false, error = IllegalStateException("Wallet changed"))
        }
    }
}

data class SwapQuoteStatusData(
    val status: SwapQuoteStatus? = null,
    val isLoading: Boolean = true,
    val error: Exception? = null,
    val savedMetadata: TransactionSwapMetadata? = null,
    private val lastReportedRefund: java.math.BigDecimal? = null,
) {
    val recipientAddress: String?
        get() {
            val address = status?.destinationAddress?.address ?: return null
            val approved = savedMetadata?.approvedRecipientHash
            return address.takeIf { approved == null || paymentRecipientHash(it) == approved }
        }

    val refund get() = (status?.refundedFormatted ?: lastReportedRefund ?: savedMetadata?.refund)
        ?.takeIf { it.signum() > 0 }

    internal fun withReport(result: SwapQuoteStatus) = copy(
        status = result,
        isLoading = false,
        error = null,
        lastReportedRefund = result.refundedFormatted ?: lastReportedRefund,
    )

    val originAsset = status?.originAsset
    val destinationAsset = status?.destinationAsset
}
