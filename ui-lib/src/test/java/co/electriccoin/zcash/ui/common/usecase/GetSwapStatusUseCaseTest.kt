package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.QuoteAdmission
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.datasource.AssetNotFoundException
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapAssetsUnavailableException
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [GetSwapStatusUseCase.invoke] emits the first non-loading [SwapQuoteStatusData]: it looks up the
 * stored metadata for the deposit address and — when present — hands it to
 * [SwapRepository.checkSwapStatus] (which validates the returned assets against it), then persists the
 * latest status to metadata and surfaces it. A missing metadata entry or a status-lookup failure is
 * surfaced as an error state with metadata left untouched. The stored-metadata/returned-asset mismatch
 * itself is covered by `SwapRepositoryImplTest`.
 */
class GetSwapStatusUseCaseTest {
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")
    private val zec = SwapAssetTestFixture.zecAsset()

    @Test
    fun emitsStatusAndPersistsMetadataOnSuccess() =
        runTest {
            val metadataRepository =
                mockk<MetadataRepository>(relaxed = true) {
                    coEvery { trackedSwap("deposit") } returns tracked(mockk())
                }
            val status = swapStatusResult()
            val swapRepository =
                mockk<SwapRepository> {
                    coEvery { checkSwapStatus(any()) } returns status
                }

            val result = GetSwapStatusUseCase(metadataRepository, swapRepository).invoke("deposit")

            assertFalse(result.isLoading)
            assertNull(result.error)
            assertEquals(status, result.status)
            coVerify(exactly = 1) {
                metadataRepository.updateSwap(any(), status)
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalledLocalLookupOffersRetryAndConfirmsOwnershipBeforeContactingTheProvider() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        var attempts = 0
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } coAnswers {
                if (++attempts == 1) kotlinx.coroutines.awaitCancellation()
                tracked(saved)
            }
        }
        val paid = swapStatusResult()
        val remote = mockk<SwapRepository> { coEvery { checkSwapStatus(saved) } returns paid }
        val details = GetReloadableSwapQuoteUseCase(GetSwapStatusUseCase(metadata, remote))
        val states = mutableListOf<SwapData>()
        backgroundScope.launch { details.observe("deposit").collect { states += it } }
        advanceTimeBy(15_001L)
        val failed = states.last()
        assertFalse(failed.isLoading)
        assertIs<IllegalStateException>(failed.error)
        coVerify(exactly = 0) { remote.checkSwapStatus(any()) }
        failed.handle.requestReload()
        runCurrent()
        assertSame(paid, states.last().status)
        coVerify(exactly = 1) { remote.checkSwapStatus(saved) }
        assertEquals(2, attempts)
    }

    @Test
    fun interruptedLookupOffersRecoveryWithoutContactingTheProvider() = runTest {
        val metadata = mockk<MetadataRepository> {
            coEvery { trackedSwap("deposit") } throws kotlinx.coroutines.CancellationException("lookup")
        }
        val remote = mockk<SwapRepository>()
        val result = GetSwapStatusUseCase(metadata, remote)("deposit")
        assertFalse(result.isLoading)
        assertIs<IllegalStateException>(result.error)
        coVerify(exactly = 0) { remote.checkSwapStatus(any()) }
    }

    @Test
    fun firstRefreshFailureRetainsSavedMetadataForPendingAndCompletedSwaps() = runTest {
        for (status in listOf(SwapStatus.PENDING, SwapStatus.SUCCESS)) {
            val saved = mockk<TransactionSwapMetadata> { every { this@mockk.status } returns status }
            val metadata = mockk<MetadataRepository>(relaxed = true) {
                coEvery { trackedSwap("deposit") } returns tracked(saved)
            }
            val failure = AssetNotFoundException("nep141:btc.omft.near")
            val repository = mockk<SwapRepository> {
                coEvery { checkSwapStatus(saved) } throws failure
            }
            val result = GetSwapStatusUseCase(metadata, repository)("deposit")
            assertSame(saved, result.savedMetadata)
            assertEquals(status, result.savedMetadata?.status)
            assertSame(failure, result.error)
            assertNull(result.status)
            coVerify(exactly = 0) { metadata.updateSwap(any(), any()) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun interruptedStatusRequestKeepsSavedDetailsAndRecoversOnTheNextPoll() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked(saved)
        }
        val settled = swapStatusResult()
        val remote = mockk<SwapRepository> {
            coEvery { checkSwapStatus(saved) } throws kotlinx.coroutines.CancellationException("client") andThen settled
        }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        assertSame(saved, states.last().savedMetadata)
        assertFalse(states.last().isLoading)
        assertIs<Exception>(states.last().error)
        coVerify(exactly = 0) { metadata.updateSwap(any(), any()) }
        advanceTimeBy(30_000)
        runCurrent()
        assertSame(settled, states.last().status)
        assertNull(states.last().error)
        coVerify(exactly = 1) { metadata.updateSwap(any(), settled) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun savedDetailsAreAvailableBeforeTheProviderFinishesAndCancellationStopsPolling() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val metadata = mockk<MetadataRepository> { coEvery { trackedSwap("deposit") } returns tracked(saved) }
        val delayed = CompletableDeferred<SwapQuoteStatus>()
        val repository = mockk<SwapRepository> { coEvery { checkSwapStatus(saved) } coAnswers { delayed.await() } }
        val states = mutableListOf<SwapQuoteStatusData>()
        val observer = backgroundScope.launch {
            GetSwapStatusUseCase(metadata, repository).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        assertSame(saved, states.last().savedMetadata)
        assertEquals(true, states.last().isLoading)
        observer.cancel()
        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 1) { repository.checkSwapStatus(saved) }
    }

    @Test
    fun surfacesErrorAndSkipsMetadataWhenStatusLookupFails() =
        runTest {
            val metadataRepository =
                mockk<MetadataRepository>(relaxed = true) {
                    coEvery { trackedSwap("deposit") } returns tracked(mockk())
                }
            val failure = SwapAssetsUnavailableException()
            val swapRepository =
                mockk<SwapRepository> {
                    coEvery { checkSwapStatus(any()) } throws failure
                }

            val result = GetSwapStatusUseCase(metadataRepository, swapRepository).invoke("deposit")

            assertFalse(result.isLoading)
            assertEquals(failure, result.error)
            assertNull(result.status)
            coVerify(exactly = 0) { metadataRepository.updateSwap(any(), any()) }
        }

    @Test
    fun failedAccountConfirmationDoesNotStartAPublicLookup() = runTest {
        val metadata = mockk<MetadataRepository> {
            coEvery { trackedSwap("deposit") } throws IllegalStateException("SDK read")
        }
        val swaps = mockk<SwapRepository>()
        val result = GetSwapStatusUseCase(metadata, swaps).invoke("deposit")
        assertFalse(result.isLoading)
        assertIs<IllegalStateException>(result.error)
        coVerify(exactly = 0) { swaps.checkSwapStatus(any()) }
    }

    @Test
    fun surfacesErrorAndSkipsStatusLookupWhenNoStoredMetadata() =
        runTest {
            val metadataRepository =
                mockk<MetadataRepository>(relaxed = true) {
                    coEvery { trackedSwap("deposit") } returns null
                }
            val swapRepository = mockk<SwapRepository>()

            val result = GetSwapStatusUseCase(metadataRepository, swapRepository).invoke("deposit")

            assertFalse(result.isLoading)
            assertIs<IllegalStateException>(result.error)
            assertNull(result.status)
            coVerify(exactly = 0) { swapRepository.checkSwapStatus(any()) }
            coVerify(exactly = 0) { metadataRepository.updateSwap(any(), any()) }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun restartResumesSavedReferenceAndRefundStopsPolling() =
        runTest {
            val saved = mockk<TransactionSwapMetadata>()
            val metadataRepository =
                mockk<MetadataRepository>(relaxed = true) {
                    coEvery { trackedSwap("deposit") } returns tracked(saved)
                }
            val pending = swapStatusResult(swapStatus = SwapStatus.PENDING)
            val processing = swapStatusResult(swapStatus = SwapStatus.PROCESSING)
            val refunded = swapStatusResult(swapStatus = SwapStatus.REFUNDED)
            val swapRepository =
                mockk<SwapRepository> {
                    coEvery { checkSwapStatus(saved) } returnsMany listOf(pending, processing, refunded)
                }
            val useCase = GetSwapStatusUseCase(metadataRepository, swapRepository)
            val firstObserver = backgroundScope.launch { useCase.observe("deposit").collect() }
            runCurrent()
            coVerify(exactly = 1) { swapRepository.checkSwapStatus(saved) }
            firstObserver.cancel()
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            coVerify(exactly = 1) { swapRepository.checkSwapStatus(saved) }

            // A fresh observer reloads the saved route and stops requesting status after refund.
            val resumed = mutableListOf<SwapQuoteStatusData>()
            backgroundScope.launch { useCase.observe("deposit").collect { resumed.add(it) } }
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(SwapStatus.REFUNDED, resumed.last().status?.status)
            assertNull(resumed.last().error)
            coVerify(exactly = 2) { metadataRepository.trackedSwap("deposit") }
            coVerify(exactly = 3) { swapRepository.checkSwapStatus(saved) }
            coVerify(exactly = 1) {
                metadataRepository.updateSwap(any(), refunded)
            }
            advanceTimeBy(120_000)
            runCurrent()
            coVerify(exactly = 3) { swapRepository.checkSwapStatus(saved) }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun retriesTransientStatusFailureAndAcceptsLateSettlement() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked(saved)
        }
        val pending = swapStatusResult(swapStatus = SwapStatus.PENDING)
        val success = swapStatusResult(swapStatus = SwapStatus.SUCCESS)
        var attempts = 0
        val repository = mockk<SwapRepository> {
            coEvery { checkSwapStatus(saved) } answers {
                when (++attempts) {
                    1 -> pending
                    2 -> throw SwapAssetsUnavailableException()
                    else -> success
                }
            }
        }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, repository).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(pending, states.last().status)
        assertIs<SwapAssetsUnavailableException>(states.last().error)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(success, states.last().status)
        assertNull(states.last().error)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(3, attempts)
    }

    private fun tracked(saved: TransactionSwapMetadata) = TrackedSwap(saved, mockk(), 0L) { true }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun identicalPayoutReplyCompletesManualCheckWithoutDroppingWarning() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val tracked = tracked(saved)
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked
        }
        val warning = UnconfirmedPayout(swapStatusResult(), BigDecimal.TEN)
        val automatic = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<Unit>()
        var attempts = 0
        val remote = mockk<SwapRepository> {
            coEvery { checkSwapStatus(saved) } coAnswers {
                when (++attempts) {
                    2 -> {
                        automatic.await()
                        error("automatic check failed")
                    }
                    3 -> blocked.await()
                    4 -> error("offline")
                }
                warning
            }
        }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        advanceTimeBy(30_001L)
        assertEquals(2, attempts)
        val retry = checkNotNull(states.last().payoutRetry)
        retry.requestReload()
        runCurrent()
        assertTrue(states.last().checkingPayout)
        assertSame(warning, states.last().status)
        retry.requestReload()
        automatic.complete(Unit)
        runCurrent()
        assertEquals(3, attempts)
        assertTrue(states.last().checkingPayout)
        assertNull(states.last().error)
        retry.requestReload()
        blocked.complete(Unit)
        runCurrent()
        assertFalse(states.last().checkingPayout)
        checkNotNull(states.last().payoutCheckedAt)
        assertEquals(3, attempts)
        retry.requestReload()
        runCurrent()
        checkNotNull(states.last().error)
        assertFalse(states.last().checkingPayout)
        retry.requestReload()
        runCurrent()
        assertNull(states.last().error)
        assertSame(warning, states.last().status)
        assertEquals(5, attempts)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun laterCommittedRefundWinsWhenTheOlderFailedPollReturnsLast() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val tracked = tracked(saved)
        val earlier = swapStatusResult(swapStatus = SwapStatus.FAILED)
        val newer = swapStatusResult(swapStatus = SwapStatus.FAILED)
        every { newer.statusUpdatedAt } returns java.time.Instant.EPOCH.plusSeconds(1)
        every { newer.refundedFormatted } returns BigDecimal.TEN
        val metadata = mockk<MetadataRepository> {
            coEvery { trackedSwap("deposit") } returns tracked
            coEvery { updateSwap(tracked, earlier) } coAnswers {
                tracked.settlements.publish(tracked, earlier, null)
                tracked.settlements.publish(tracked, newer, BigDecimal.TEN)
            }
        }
        val remote = mockk<SwapRepository> { coEvery { checkSwapStatus(saved) } returns earlier }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        assertEquals(newer, states.last().status)
        assertEquals(BigDecimal.TEN, states.last().refund)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun activityWarningRestoresRefreshAcrossPendingFailedAndExpiredReceipts() = runTest {
        for (outcome in listOf(SwapStatus.PENDING, SwapStatus.FAILED, SwapStatus.EXPIRED)) {
            val saved = mockk<TransactionSwapMetadata>()
            val tracked = tracked(saved)
            val metadata = mockk<MetadataRepository>(relaxed = true) {
                coEvery { trackedSwap("deposit") } returns tracked
            }
            val initial = swapStatusResult(swapStatus = outcome)
            val refund = swapStatusResult(swapStatus = SwapStatus.REFUNDED)
            val remote = mockk<SwapRepository> {
                coEvery { checkSwapStatus(saved) } returns initial andThenThrows
                    IllegalStateException("offline") andThen refund
            }
            val states = mutableListOf<SwapQuoteStatusData>()
            backgroundScope.launch {
                GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
            }
            runCurrent()
            assertEquals(initial, states.last().status)
            if (outcome.isTerminal) {
                advanceTimeBy(30_001)
                coVerify(exactly = 1) { remote.checkSwapStatus(saved) }
            }
            val warning = UnconfirmedPayout(swapStatusResult(), BigDecimal.TEN)
            tracked.settlements.publish(tracked, warning, null)
            runCurrent()
            checkNotNull(states.last().payoutRetry).requestReload()
            runCurrent()
            assertEquals(warning, states.last().status)
            checkNotNull(states.last().error)
            checkNotNull(states.last().payoutRetry).requestReload()
            runCurrent()
            assertEquals(refund, states.last().status)
            assertNull(states.last().payoutRetry)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun settledReceiptFollowsLaterRefundCorrectionsWithoutPollingAgain() = runTest {
        fun record(amount: BigDecimal?) = mockk<TransactionSwapMetadata> {
            every { recordedStatus } returns SwapStatus.PROCESSING
            every { payoutUnconfirmed } returns false
            every { refund } returns amount
        }
        val saved = record(BigDecimal.ONE)
        val updates = MutableSharedFlow<TransactionSwapMetadata>(extraBufferCapacity = 1)
        val tracked = TrackedSwap(saved, mockk(), 0L, updates) { true }
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked
        }
        val report = swapStatusResult(swapStatus = SwapStatus.PROCESSING)
        every { report.refundedFormatted } returns BigDecimal.ZERO
        val remote = mockk<SwapRepository> { coEvery { checkSwapStatus(saved) } returns report }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        updates.emit(saved)
        runCurrent()
        assertNull(states.last().refund)
        fun commit(outcome: SwapStatus, amount: BigDecimal?) {
            val next = swapStatusResult(swapStatus = outcome)
            every { next.refundedFormatted } returns amount
            tracked.settlements.publish(tracked, next, amount ?: BigDecimal.ONE)
        }
        // Another poll saved one during processing. The first settlement omits the refund.
        commit(SwapStatus.REFUNDED, null)
        runCurrent()
        assertEquals(BigDecimal.ONE, states.last().refund)
        // The metadata StateFlow can skip both writes when a value changes and changes back.
        commit(SwapStatus.REFUNDED, BigDecimal.ZERO)
        commit(SwapStatus.REFUNDED, BigDecimal.ONE)
        runCurrent()
        assertEquals(BigDecimal.ONE, states.last().refund)
        commit(SwapStatus.SUCCESS, BigDecimal.TEN)
        runCurrent()
        assertEquals(SwapStatus.SUCCESS, states.last().withCurrentSettlement(saved).status?.status)
        commit(SwapStatus.REFUNDED, BigDecimal.TEN)
        runCurrent()
        assertEquals(BigDecimal.TEN, states.last().refund)
        assertEquals(SwapStatus.REFUNDED, states.last().status?.status)
        commit(SwapStatus.REFUNDED, BigDecimal.ZERO)
        runCurrent()
        assertNull(states.last().withCurrentSettlement(saved).refund)
        advanceTimeBy(30_001)
        coVerify(exactly = 1) { remote.checkSwapStatus(saved) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun standaloneDetailsRecoverAnotherObserversRefundDuringOutage() = runTest {
        val saved = mockk<TransactionSwapMetadata>()
        val updates = MutableSharedFlow<TransactionSwapMetadata>(extraBufferCapacity = 1)
        val tracked = TrackedSwap(saved, mockk(), 0L, updates) { true }
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked
        }
        val earlier = swapStatusResult(swapStatus = SwapStatus.PROCESSING)
        val remote = mockk<SwapRepository> {
            coEvery { checkSwapStatus(saved) } returns earlier andThenThrows IllegalStateException()
        }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        assertSame(earlier, states.last().status)
        updates.emit(mockk {
            every { recordedStatus } returns SwapStatus.REFUNDED
            every { refund } returns BigDecimal.TEN
        })
        advanceTimeBy(30_001)
        runCurrent()
        assertNull(states.last().status)
        assertEquals(BigDecimal.TEN, states.last().refund)
        assertIs<IllegalStateException>(states.last().error)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun completedSwapClearsOnAccountChangeWithoutAnotherPoll() = runTest {
        assertAccountChangeClears(swapStatusResult())
        assertAccountChangeClears(UnconfirmedPayout(swapStatusResult(), BigDecimal.TEN))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun kotlinx.coroutines.test.TestScope.assertAccountChangeClears(result: SwapQuoteStatus) {
        var current = true
        val checks = MutableSharedFlow<Unit>()
        val tracked = TrackedSwap(mockk(), mockk(), 0L, ownershipChecks = checks) { current }
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap("deposit") } returns tracked
        }
        val remote = mockk<SwapRepository> { coEvery { checkSwapStatus(tracked.saved) } returns result }
        val states = mutableListOf<SwapQuoteStatusData>()
        backgroundScope.launch {
            GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
        }
        runCurrent()
        assertSame(result, states.last().status)
        val retry = states.last().payoutRetry
        current = false
        checks.emit(Unit)
        runCurrent()
        retry?.requestReload()
        runCurrent()
        assertNull(states.last().status)
        assertNull(states.last().savedMetadata)
        assertIs<IllegalStateException>(states.last().error)
        coVerify(exactly = 1) { remote.checkSwapStatus(any()) }
    }

    @Test
    fun changedSelectionDropsTheLateProviderResponse() = runTest {
        var current = true
        val tracked = TrackedSwap(mockk(), mockk(), 0L) { current }
        val metadata = mockk<MetadataRepository> {
            coEvery { trackedSwap("deposit") } returns tracked
        }
        val remote = swapStatusResult()
        val swaps = mockk<SwapRepository> {
            coEvery { checkSwapStatus(tracked.saved) } coAnswers {
                val admission = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[QuoteAdmission])
                admission.requireCurrent()
                current = false
                assertFalse(admission.permits())
                remote
            }
        }
        // A lost account must clear immediately, without waiting for the next 30-second poll.
        val result = kotlinx.coroutines.withTimeout(1_000) { GetSwapStatusUseCase(metadata, swaps)("deposit") }
        assertNull(result.status)
        assertNull(result.savedMetadata)
        assertIs<IllegalStateException>(result.error)
        coVerify(exactly = 0) { metadata.updateSwap(any(), any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun laterOmissionKeepsTheLastReportedRefundIncludingZero() = runTest {
        for (amount in listOf(BigDecimal.ZERO, BigDecimal.TEN)) {
            val saved = mockk<TransactionSwapMetadata> { every { refund } returns BigDecimal.ONE }
            val metadata = mockk<MetadataRepository>(relaxed = true) {
                coEvery { trackedSwap("deposit") } returns tracked(saved)
            }
            val first = swapStatusResult(swapStatus = SwapStatus.PROCESSING)
            every { first.refundedFormatted } returns amount
            val last = swapStatusResult()
            val remote = mockk<SwapRepository> {
                coEvery { checkSwapStatus(saved) } returnsMany listOf(first, last)
            }
            val states = mutableListOf<SwapQuoteStatusData>()
            val observer = backgroundScope.launch {
                GetSwapStatusUseCase(metadata, remote).observe("deposit").collect { states.add(it) }
            }
            runCurrent()
            val expected = amount.takeIf { it.signum() > 0 }
            assertEquals(expected, states.last().refund)
            advanceTimeBy(30_000)
            runCurrent()
            assertSame(last, states.last().status)
            assertEquals(expected, states.last().refund)
            observer.cancel()
        }
    }

    @Test
    fun identicalProcessingPollsSignalTheHourBoundaryOnce() {
        val report = swapStatusResult(swapStatus = SwapStatus.PROCESSING)
        val update = java.time.Instant.ofEpochSecond(7200)
        every { report.statusUpdatedAt } returns update
        every { report.timestamp } returns java.time.Instant.EPOCH
        val before = SwapQuoteStatusData().withReport(report, update.plusSeconds(3590))
        val due = before.withReport(report, update.plusSeconds(3600))
        kotlin.test.assertNotEquals(before, due)
        assertEquals(due, due.withReport(report, update.plusSeconds(3630)))
        assertEquals(before, before.withReport(report, update.plusSeconds(3599)))
    }

    private fun swapStatusResult(
        origin: SwapAsset = btc,
        destination: SwapAsset = zec,
        swapStatus: SwapStatus = SwapStatus.SUCCESS
    ): SwapQuoteStatus =
        mockk {
            every { originAsset } returns origin
            every { destinationAsset } returns destination
            every { refundedFormatted } returns null
            every { status } returns swapStatus
            every { statusUpdatedAt } returns java.time.Instant.EPOCH
            every { amountOutFormatted } returns BigDecimal("1.23")
            every { mode } returns SwapMode.EXACT_INPUT
        }
}
