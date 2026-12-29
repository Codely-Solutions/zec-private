package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.QuoteAdmission
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import android.content.Context
import co.electriccoin.zcash.ui.screen.donation.DonationPreferences
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.ProcessingNotice
import co.electriccoin.zcash.ui.common.model.processingNotice
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import kotlinx.coroutines.flow.firstOrNull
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
            send(SwapQuoteStatusData())
            val tracked = runCatchingRecoverable { resolve() }.getOrNull()
            if (tracked == null || !tracked.current()) {
                send(unavailable())
                return@channelFlow
            }
            val data = MutableStateFlow(SwapQuoteStatusData(savedMetadata = tracked.saved))
            val observation = launch {
                launch {
                    data.collect { send(if (tracked.current()) it else unavailable()) }
                }
                launch {
                    tracked.updates.collect { saved ->
                        data.update { if (tracked.current()) it.withTrackedUpdate(saved) else it }
                    }
                }
                poll(tracked, data)
            }
            // A terminal report stops polling, but its addresses are still on screen.
            tracked.ownershipChecks.firstOrNull { !tracked.current() }?.let {
                observation.cancel()
                send(unavailable())
            }
        }

    private fun unavailable() =
        SwapQuoteStatusData(isLoading = false, error = IllegalStateException("Swap unavailable for this wallet"))

    @Suppress("TooGenericExceptionCaught", "LoopWithTooManyJumpStatements")
    private suspend fun poll(tracked: TrackedSwap, data: MutableStateFlow<SwapQuoteStatusData>) {
        while (tracked.current()) {
            try {
                val result = kotlinx.coroutines.withContext(QuoteAdmission(tracked.current)) {
                    runCatchingRecoverable { swapRepository.checkSwapStatus(tracked.saved) }
                }.getOrThrow()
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
            data.value = unavailable()
        }
    }
}

data class SwapQuoteStatusData(
    val status: SwapQuoteStatus? = null,
    val isLoading: Boolean = true,
    val error: Exception? = null,
    val savedMetadata: TransactionSwapMetadata? = null,
    private val lastReportedRefund: java.math.BigDecimal? = null,
    // Equal provider replies should emit once when the one-hour notice changes.
    private val noticeAtPoll: ProcessingNotice? = null,
) {
    val recipientAddress: String?
        get() {
            val address = status?.destinationAddress?.address ?: return null
            val approved = savedMetadata?.approvedRecipientHash
            return address.takeIf { approved == null || paymentRecipientHash(it) == approved }
        }

    val refund get() = (lastReportedRefund ?: status?.refundedFormatted ?: savedMetadata?.refund)
        ?.takeIf { it.signum() > 0 }

    // Only the ordered updates for this deposit can correct an already settled report.
    // A linked transaction snapshot may replay older metadata during a refresh.
    internal fun withTrackedUpdate(saved: TransactionSwapMetadata): SwapQuoteStatusData {
        val current = withCurrentSettlement(saved)
        if (status?.status?.isSettlement != true || saved.recordedStatus != status.status) return current
        val amount = saved.refund
        return if (amount != null && savedMetadata?.refund?.compareTo(amount) != 0) {
            current.copy(lastReportedRefund = amount)
        } else {
            current
        }
    }

    // Another observer can settle a refund while this screen finishes polling an older failure.
    internal fun hasIdleRefund(address: String?) =
        !isLoading && error == null && status == null && savedMetadata?.recordedStatus == SwapStatus.REFUNDED &&
            savedMetadata.depositAddress == address && !address.isNullOrBlank()

    internal fun withReport(result: SwapQuoteStatus, now: java.time.Instant = java.time.Instant.now()) = copy(
        noticeAtPoll = result.processingNotice(now),
        status = result,
        isLoading = false,
        error = null,
        lastReportedRefund = result.refundedFormatted ?: lastReportedRefund,
    )

    val originAsset = status?.originAsset
    val destinationAsset = status?.destinationAsset
}
