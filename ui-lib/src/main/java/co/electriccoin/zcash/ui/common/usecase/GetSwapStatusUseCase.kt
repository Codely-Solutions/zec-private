package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.QuoteAdmission
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.repository.refundHash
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

// A failed metadata read can leave the account stream without an entry until it is reopened.
// Bound local confirmation independently of the network request and keep caller cancellation.
internal suspend fun resolveSwapOwner(resolve: suspend () -> TrackedSwap?) =
    withTimeoutOrNull(15.seconds) { resolve() }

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
            val tracked = try {
                runCatchingRecoverable { resolveSwapOwner(resolve) }.getOrNull()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (tracked == null || !tracked.current()) {
                send(unavailable())
                return@channelFlow
            }
            val data = MutableStateFlow(SwapQuoteStatusData(savedMetadata = tracked.saved))
            val detach = tracked.settlements.listen(tracked) { report, refund ->
                data.update { it.withReport(report).copy(lastReportedRefund = refund) }
            }
            // Wake this poller instead of discarding the last warning during a manual refresh.
            val retry = object : ReloadHandle {
                override fun requestReload() {
                    data.update { it.beginPayoutCheck() }
                }
            }
            val observation = launch {
                launch {
                    data.collect {
                        val retryable = it.status is UnconfirmedPayout
                        val report = if (retryable) it.copy(payoutRetry = retry) else it
                        send(if (tracked.current()) report else unavailable())
                    }
                }
                launch {
                    tracked.updates.collect { saved ->
                        data.update { if (tracked.current()) it.withCurrentSettlement(saved) else it }
                    }
                }
                poll(tracked, data)
            }
            observation.invokeOnCompletion { detach() }
            // A terminal report stops polling, but its addresses are still on screen.
            tracked.ownershipChecks.firstOrNull { !tracked.current() }?.let {
                observation.cancel()
                send(unavailable())
            }
        }

    private fun unavailable() =
        SwapQuoteStatusData(isLoading = false, error = IllegalStateException("Swap unavailable for this wallet"))

    private suspend fun pollOnce(tracked: TrackedSwap, data: MutableStateFlow<SwapQuoteStatusData>) {
        if (data.value.settled) return
        val result = kotlinx.coroutines.withContext(QuoteAdmission(tracked.current)) {
            runCatchingRecoverable { swapRepository.checkSwapStatus(tracked.saved) }
        }.getOrThrow()
        if (tracked.current()) {
            val beforeSave = data.value.status
            metadataRepository.updateSwap(tracked, result)
            if (!tracked.current()) return
            if (result.status == SwapStatus.SUCCESS) donationPreferences?.recordSuccessfulTransaction()
            // A concurrent commit may already have superseded this response.
            data.update {
                val stale = it.status is UnconfirmedPayout &&
                    result !is UnconfirmedPayout && !result.status.isSettlement
                if (it.settled || stale || it.status !== beforeSave) it else it.withReport(result)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "LoopWithTooManyJumpStatements")
    private suspend fun poll(
        tracked: TrackedSwap,
        data: MutableStateFlow<SwapQuoteStatusData>,
    ) {
        while (tracked.current()) {
            val manual = data.value.checkingPayout
            try {
                pollOnce(tracked, data)
                if (manual) data.update { it.finishPayoutCheck() }
            } catch (e: Exception) {
                // A cancelled client call must not retire a still-visible receipt or its ownership checks.
                currentCoroutineContext().ensureActive()
                if (!tracked.current()) break
                data.update {
                    if (it.settled || (!manual && it.checkingPayout)) it
                    else it.copy(isLoading = false, error = e, checkingPayout = false)
                }
            }
            if (!tracked.current()) break
            // A committed refund update or payout warning can move a failed receipt back into processing.
            if (data.value.status?.status?.isTerminal == true) {
                data.first { it.status?.status?.isTerminal == false }
            }
            withTimeoutOrNull(30.seconds) { data.first { it.checkingPayout } }
        }
        if (!tracked.current()) {
            data.value = unavailable()
        }
    }
}

internal fun TransactionSwapMetadata?.conflictingRefund(address: String?, report: SwapQuoteStatusData?): Boolean {
    val approved = this?.approvedRefundHash ?: return false
    val live = report?.status
    val matches = address == depositAddress && (live == null || live.depositAddress.address == address)
    return matches && co.electriccoin.zcash.ui.common.repository.refundConflict(
        approved, live?.refundHash(), refundAddressConflict, live?.status ?: status,
        live?.refundedFormatted ?: report?.refund ?: refund
    )
}

data class SwapQuoteStatusData(
    val status: SwapQuoteStatus? = null,
    val isLoading: Boolean = true,
    val error: Exception? = null,
    val savedMetadata: TransactionSwapMetadata? = null,
    private val lastReportedRefund: java.math.BigDecimal? = null,
    // Equal provider replies should emit once when the one-hour notice changes.
    private val noticeAtPoll: ProcessingNotice? = null,
    internal val payoutRetry: ReloadHandle? = null,
    internal val checkingPayout: Boolean = false,
    internal val payoutCheckedAt: java.time.Instant? = null,
) {
    internal fun beginPayoutCheck() =
        if (status is UnconfirmedPayout) copy(checkingPayout = true, error = null) else this

    internal fun finishPayoutCheck() =
        if (checkingPayout) copy(checkingPayout = false, payoutCheckedAt = java.time.Instant.now()) else this

    val recipientAddress: String?
        get() {
            val address = status?.destinationAddress?.address ?: return null
            val approved = savedMetadata?.approvedRecipientHash
            return address.takeIf { approved == null || paymentRecipientHash(it) == approved }
        }

    internal fun offlineDeposit(address: String?, saved: TransactionSwapMetadata? = savedMetadata) =
        saved?.takeIf {
            error != null && status == null && !address.isNullOrBlank() && it.depositAddress == address &&
                it.recordedStatus == SwapStatus.INCOMPLETE_DEPOSIT
        }?.recordedStatus

    internal val settled get() = status?.status?.isSettlement == true

    val refund get() = (status?.refundedFormatted ?: lastReportedRefund ?: savedMetadata?.refund)
        ?.takeIf { it.signum() > 0 }

    // Another observer can settle a refund while this screen finishes polling an older failure.
    internal fun hasIdleRefund(address: String?) =
        !isLoading && error == null && status == null && savedMetadata?.recordedStatus == SwapStatus.REFUNDED &&
            savedMetadata.depositAddress == address && !address.isNullOrBlank()

    internal fun withReport(result: SwapQuoteStatus, now: java.time.Instant = java.time.Instant.now()) = copy(
        checkingPayout = checkingPayout && result is UnconfirmedPayout,
        payoutCheckedAt = payoutCheckedAt.takeIf { result is UnconfirmedPayout },
        noticeAtPoll = result.processingNotice(now),
        status = result,
        isLoading = false,
        error = null,
        lastReportedRefund = result.refundedFormatted ?: lastReportedRefund,
    )

    val originAsset = status?.originAsset
    val destinationAsset = status?.destinationAsset
}
