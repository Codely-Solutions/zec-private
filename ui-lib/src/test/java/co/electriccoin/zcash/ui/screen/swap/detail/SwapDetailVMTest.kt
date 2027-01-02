package co.electriccoin.zcash.ui.screen.swap.detail

import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetReloadableSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.ReloadHandle
import co.electriccoin.zcash.ui.common.usecase.SwapData
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiMessageState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.styledStringResource
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.CommonTransactionDetailMapper
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState.Mode
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class SwapDetailFixture {
    private val harnesses = mutableListOf<SwapReceiptHarness>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // Currency-number builders also resolve the default ticker position through Android ICU.
        mockkObject(FiatCurrency.USD)
        every { FiatCurrency.USD.symbol } returns "$"
    }

    @AfterTest
    fun tearDown() {
        harnesses.forEach(SwapReceiptHarness::close)
        harnesses.clear()
        unmockkObject(FiatCurrency.USD)
        Dispatchers.resetMain()
    }

    protected fun TestScope.harness(initial: SwapQuoteStatusData): SwapReceiptHarness {
        var requests = 0
        val reload = mockk<ReloadHandle> {
            every { requestReload() } answers { requests += 1 }
        }
        val upstream = MutableStateFlow(SwapData(initial, reload))
        val source = mockk<GetReloadableSwapQuoteUseCase> {
            every { observe(DEPOSIT) } returns upstream
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val vm = SwapDetailVM(
            source, SwapDetailArgs(DEPOSIT), router, clipboard,
            CommonTransactionDetailMapper(), SwapSupportMapper()
        )
        vm.captureDetailVisit = { "detail" to { true } }
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        return SwapReceiptHarness(vm, upstream, reload, router, collector, clipboard) { requests }.also(harnesses::add)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class SwapDetailRefundTest : SwapDetailFixture() {
    @Test
    fun outgoingRefundChecksTheReservedAddressWithoutOfferingIncomingActions() = runTest {
        val saved = saved(
            SwapStatus.REFUNDED,
            SwapAssetTestFixture.zecSimpleAsset(),
            SwapAssetTestFixture.simpleAsset("USDC", "eth"),
        ).copy(hasFundingReservation = true, approvedRefundHash = paymentRecipientHash("fresh"))
        val report = status(SwapStatus.REFUNDED)
        every { report.refundAddress } returns DynamicSwapAddress("other")
        val data = SwapQuoteStatusData(report, false, savedMetadata = saved)
        val details = harness(data)
        assertTrue(details.state().refundConflict)
        assertNotNull(details.state().refresh)
        assertNull(details.state().refundAddress)
        details.emit(data.copy(status = null, savedMetadata = saved.copy(refundAddressConflict = true)))
        runCurrent()
        assertTrue(details.state().refundConflict)
        details.emit(data.copy(savedMetadata = saved.copy(approvedRefundHash = null)))
        runCurrent()
        assertFalse(details.state().refundConflict)
    }

    @Test
    fun simultaneousRefundConflictKeepsPaymentShortfallVisible() = runTest {
        val saved = saved(SwapStatus.PROCESSING).copy(
            payoutUnconfirmed = true,
            approvedRefundHash = paymentRecipientHash("approved"),
            refund = BigDecimal.ONE,
            refundAddressConflict = true,
        )
        val report = status(SwapStatus.SUCCESS)
        every { report.refundedFormatted } returns BigDecimal.ONE
        every { report.refundAddress } returns DynamicSwapAddress("other")
        val short = co.electriccoin.zcash.ui.common.model.UnconfirmedPayout(report, BigDecimal.TEN)
        val data = SwapQuoteStatusData(short, false, savedMetadata = saved)
        val details = harness(data)
        for (receipt in listOf(data, data.copy(status = null, error = unavailable()))) {
            details.emit(receipt)
            runCurrent()
            assertEquals(stringRes(R.string.private_refund_conflict), details.state().refundWarning?.title)
            assertTrue(details.state().showDiagnostics)
            assertEquals(stringRes(R.string.private_payout_unconfirmed), details.state().message?.title)
        }
    }

    @Test
    fun reportedRefundMattersEvenBeforeASuccessOrFullRefund() = runTest {
        listOf(SwapStatus.FAILED, SwapStatus.PROCESSING).forEach { phase ->
            val saved = saved(phase).copy(approvedRefundHash = paymentRecipientHash("approved"))
            fun report(address: String) = status(phase).also {
                every { it.refundedFormatted } returns BigDecimal.ONE
                every { it.refundAddress } returns DynamicSwapAddress(address)
            }
            val data = SwapQuoteStatusData(status = report("other"), isLoading = false, savedMetadata = saved)
            val details = harness(data)
            assertTrue(details.state().warningFirst, phase.name)
            assertNull(details.state().refundAddress)
            val conflict = saved.copy(refundAddressConflict = true, refund = BigDecimal.ONE)
            details.emit(data.copy(status = null, savedMetadata = conflict, error = unavailable()))
            runCurrent()
            assertTrue(details.state().warningFirst)
            details.emit(data.copy(status = report("approved"), savedMetadata = conflict))
            runCurrent()
            assertNotNull(details.state().refundAddress)
        }
    }

    @Test
    fun partialRefundConflictOnSuccessCanBeCheckedAndCorrected() = runTest {
        val saved = saved(SwapStatus.SUCCESS).copy(approvedRefundHash = paymentRecipientHash("approved"))
        fun report(address: String) = status(SwapStatus.SUCCESS).also {
            every { it.refundedFormatted } returns BigDecimal.ONE
            every { it.refundAddress } returns DynamicSwapAddress(address)
        }
        val data = SwapQuoteStatusData(status = report("other"), isLoading = false, savedMetadata = saved)
        val details = harness(data)
        assertTrue(details.state().warningFirst)
        assertNotNull(details.state().refresh).onClick()
        assertEquals(1, details.reloadRequests())
        assertNotNull(details.state().primaryButton)
        val conflict = saved.copy(refundAddressConflict = true, refund = BigDecimal.ONE)
        details.emit(data.copy(status = null, savedMetadata = conflict, error = unavailable()))
        runCurrent()
        assertTrue(details.state().warningFirst)
        assertNotNull(details.state().offlineSupport)
        details.emit(data.copy(status = report("approved"), savedMetadata = conflict))
        runCurrent()
        assertNotNull(details.state().refundAddress)
        assertNull(details.state().message)
    }

    @Test
    fun conflictingRefundNeedsAttentionAndKeepsRefreshAndSupport() = runTest {
        val approved = saved(SwapStatus.REFUNDED).copy(approvedRefundHash = paymentRecipientHash("expected"))
        val report = status(SwapStatus.REFUNDED)
        every { report.refundAddress } returns DynamicSwapAddress("different")
        val live = SwapQuoteStatusData(isLoading = false, savedMetadata = approved, status = report)
        val harness = harness(live)
        assertNull(harness.state().refundAddress)
        assertEquals(ZashiMessageState.Type.ERROR, assertNotNull(harness.state().refundWarning).type)
        assertNotNull(harness.state().refresh).onClick()
        assertEquals(1, harness.reloadRequests())
        assertNotNull(harness.state().primaryButton)
        assertTrue(harness.state().warningFirst)
        val conflict = approved.copy(refundAddressConflict = true)
        harness.emit(live.copy(status = null, savedMetadata = conflict, error = unavailable()))
        runCurrent()
        assertEquals(stringRes(R.string.private_refund_conflict), harness.state().refundWarning?.title)
        assertNotNull(harness.state().primaryButton)
        assertNotNull(harness.state().offlineSupport)
        val corrected = status(SwapStatus.REFUNDED)
        every { corrected.refundAddress } returns DynamicSwapAddress("expected")
        harness.emit(live.copy(status = corrected, savedMetadata = conflict))
        runCurrent()
        assertEquals(ZashiMessageState.Type.WARNING, assertNotNull(harness.state().message).type)
        assertNotNull(harness.state().refundAddress)
        harness.emit(live.copy(savedMetadata = approved.copy(approvedRefundHash = null)))
        runCurrent()
        assertEquals(ZashiMessageState.Type.WARNING, assertNotNull(harness.state().message).type)
    }

    @Test
    fun refundAddressRequiresAMatchingApprovalAndCurrentReceipt() = runTest {
        val original = "synthetic-refund"
        val approved = saved(SwapStatus.REFUNDED).copy(approvedRefundHash = paymentRecipientHash(original))
        val report = status(SwapStatus.REFUNDED)
        every { report.refundAddress } returns DynamicSwapAddress(original)
        val live = SwapQuoteStatusData(isLoading = false, savedMetadata = approved, status = report)
        val harness = harness(live)
        val copy = assertNotNull(harness.state().refundAddress?.onClick)
        copy()
        for (replacement in listOf(
            live.copy(error = unavailable()),
            live.copy(savedMetadata = approved.copy(approvedRefundHash = null)),
            live.copy(savedMetadata = approved.copy(approvedRefundHash = paymentRecipientHash("other"))),
            live.copy(savedMetadata = approved.copy(depositAddress = "other")),
        )) {
            harness.emit(replacement)
            runCurrent()
            assertNull(harness.state().refundAddress)
            copy()
        }
        verify(exactly = 1) { harness.clipboard(original) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class SwapDetailVMTest : SwapDetailFixture() {
    @Test
    fun pendingSavedSwapSurvivesTheFirstStatusFailure() = runTest {
        val saved = saved(SwapStatus.PENDING)
        val harness = harness(SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = saved))

        assertSaved(harness.state(), saved)
        assertEquals(stringRes(R.string.swapAndPay_status_pendingDeposit), harness.state().transactionHeader.title)
        assertNotNull(harness.state().infoFooter)
        assertNeutralRetry(harness)
    }

    @Test
    fun originalDeadlineSurvivesAnOutageAndNeverComesFromAProviderRefresh() = runTest {
        val deadline = Instant.ofEpochMilli(1800000123456L)
        val incoming = saved(SwapStatus.INCOMPLETE_DEPOSIT).copy(originalDepositDeadline = deadline)
        val harness = harness(SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = incoming))
        val expected = StringResource.ByDeadline(deadline.atZone(java.time.ZoneId.systemDefault())).withStyle()
        assertEquals(expected, harness.state().originalDeadline?.message)
        val live = SwapQuoteStatusData(isLoading = false, savedMetadata = incoming, status = status(SwapStatus.PENDING))
        harness.emit(live)
        runCurrent()
        assertEquals(expected, harness.state().originalDeadline?.message)
        for (other in listOf(
            incoming.copy(originalDepositDeadline = null),
            incoming.copy(depositAddress = "other"),
            incoming.copy(hasFundingReservation = true),
        )) {
            harness.emit(live.copy(savedMetadata = other))
            runCurrent()
            assertNull(harness.state().originalDeadline)
        }
    }

    @Test
    fun changedMinimumCannotSuggestAWrongShortfall() = runTest {
        val saved = saved(SwapStatus.INCOMPLETE_DEPOSIT).copy(originalMinimumDeposit = BigDecimal("0.98"))
        val offline = SwapQuoteStatusData(isLoading = false, savedMetadata = saved, error = unavailable())
        val harness = harness(offline)
        assertFalse(harness.state().showExchangePreview)
        assertNotNull(harness.state().outputDetail.message)
        assertEquals(stringRes(R.string.private_swap_saved_output), harness.state().outputDetail.title)
        val original = assertNotNull(harness.state().minimumDeposit)
        assertEquals(stringRes(R.string.private_original_minimum), original.title)
        val report = status(SwapStatus.INCOMPLETE_DEPOSIT)
        val live = offline.copy(status = report, error = null)
        harness.emit(live)
        runCurrent()
        val conflict = harness.state()
        assertFalse(conflict.showExchangePreview)
        assertTrue(conflict.showQuoteInDetails)
        assertEquals(stringRes(R.string.private_quoted_output), conflict.outputDetail.title)
        assertEquals(original.message, conflict.minimumDeposit?.message)
        assertEquals(styledStringResource(R.string.private_deposit_minimum_conflict), conflict.message?.text)
        assertNotNull(conflict.refresh)
        harness.emit(live.copy(savedMetadata = saved.copy(originalMinimumDeposit = BigDecimal("0.9900"))))
        runCurrent()
        val verified = assertNotNull(harness.state().message)
        assertTrue(verified.text != verified.visibleText(balancesAvailable = false))
    }

    @Test
    fun retiredReceiptCannotReplayOrCopyTheOldDeposit() = runTest {
        val harness = harness(SwapQuoteStatusData(savedMetadata = saved(SwapStatus.PENDING)))
        val copy = requireNotNull(harness.state().depositTo?.onClick)
        harness.collector.cancel()
        testScheduler.advanceTimeBy(cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds)
        runCurrent()
        assertNull(harness.vm.state.value)
        copy()
        verify(exactly = 0) { harness.clipboard(DEPOSIT) }
    }

    @Test
    fun onlyCurrentMatchingIncomingHistoryCanCopyTheDepositReference() = runTest {
        val incoming = saved(SwapStatus.PENDING)
        val harness = harness(SwapQuoteStatusData())
        assertNull(harness.state().depositTo)
        harness.emit(SwapQuoteStatusData(savedMetadata = incoming.copy(depositAddress = "other")))
        runCurrent()
        assertNull(harness.state().depositTo)
        for (status in listOf(SwapStatus.PENDING, SwapStatus.EXPIRED, SwapStatus.SUCCESS, SwapStatus.REFUNDED)) {
            harness.emit(SwapQuoteStatusData(savedMetadata = saved(status)))
            runCurrent()
            val historical = assertNotNull(harness.state().depositTo)
            val copy = assertNotNull(historical.onClick)
            assertNotNull(historical.trailingIcon)
            harness.emit(SwapQuoteStatusData())
            runCurrent()
            copy()
        }
        verify(exactly = 0) { harness.clipboard(DEPOSIT) }
    }

    @Test
    fun onlyDisplayedProviderIdentifiersCanBeCopiedWithoutAnExplorer() = runTest {
        val id = "ab".repeat(32)
        val report = status(SwapStatus.FAILED, SwapAssetTestFixture.asset("ltc", "ltc"))
        every { report.originTransactionIds } returns listOf(id, id, "https://example.org/$id")
        val harness = harness(SwapQuoteStatusData(report, false))
        val links = harness.state().explorerLinks
        assertEquals(0, links.count { it.onOpen != null })
        val copy = links.mapNotNull { it.onCopy }.single()
        copy()
        harness.vm.captureDetailVisit = { "detail" to { false } }
        copy()
        harness.vm.captureDetailVisit = { "detail" to { true } }
        harness.emit(SwapQuoteStatusData())
        runCurrent()
        copy()
        verify(exactly = 1) { harness.clipboard(id) }
    }

    @Test
    fun stalledSwapKeepsHelpWhenTheNextPollFails() = runTest {
        val saved = saved(SwapStatus.PROCESSING)
        val live = status(SwapStatus.PROCESSING)
        val initial = SwapQuoteStatusData(status = live, isLoading = false, savedMetadata = saved)
        val details = harness(initial)
        assertEquals(stringRes(R.string.reportSwap_title), assertNotNull(details.state().primaryButton).text)
        val failed = initial.copy(error = unavailable())
        details.emit(failed)
        runCurrent()
        assertNotNull(details.state().primaryButton).onClick()
        assertEquals(1, details.reloadRequests())
        val stale = details.supportRoute(assertNotNull(details.state().offlineSupport))
        assertNotNull(stale())
        details.emit(failed.copy(status = null))
        runCurrent()
        assertNotNull(details.state().offlineSupport)
        assertNull(stale())
        val recent = saved.copy(lastUpdated = Instant.now(), lastDatedReport = Instant.now())
        details.emit(failed.copy(status = null, savedMetadata = recent))
        runCurrent()
        assertNull(details.state().offlineSupport)
    }

    @Test
    fun offlineDiagnosticsKeepRetryAndRequireTheCurrentSavedSwap() = runTest {
        val saved = saved(SwapStatus.INCOMPLETE_DEPOSIT)
        val offline = SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = saved)
        val harness = harness(offline)
        val refresh = assertNotNull(harness.state().primaryButton)
        assertEquals(stringRes(R.string.private_refresh_swap), refresh.text)
        refresh.onClick()
        assertEquals(1, harness.reloadRequests())
        val command = harness.supportRoute(assertNotNull(harness.state().offlineSupport))
        assertNotNull(command())
        harness.emit(offline.copy(status = status(SwapStatus.INCOMPLETE_DEPOSIT)))
        runCurrent()
        assertNull(harness.state().minimumDeposit)
        assertNull(harness.state().refresh)
        val export = assertNotNull(harness.state().offlineSupport)
        harness.vm.captureDetailVisit = { "detail" to { false } }
        assertNull(command())
        assertNull(harness.supportRoute(export)())
        harness.emit(offline.copy(savedMetadata = saved.copy(depositAddress = "other")))
        runCurrent()
        assertNull(harness.state().offlineSupport)
    }

    @Test
    fun incompleteDepositShowsMinimumAndOffersStatusSupportAndCopy() = runTest {
        val harness = harness(SwapQuoteStatusData(
            status = status(SwapStatus.INCOMPLETE_DEPOSIT), savedMetadata = saved(SwapStatus.INCOMPLETE_DEPOSIT),
            isLoading = false,
        ))
        val state = harness.state()
        assertNotNull(state.minimumDeposit)
        assertNotNull(state.primaryButton)
        assertNotNull(state.refresh).onClick()
        assertEquals(1, harness.reloadRequests())
        val copy = assertNotNull(state.depositTo?.onClick)
        copy()
        harness.vm.captureDetailVisit = { "detail" to { false } }
        copy()
        verify(exactly = 1) { harness.clipboard(DEPOSIT) }
    }

    @Test
    fun refreshFailureKeepsTheSavedWarningWithoutReusingTheShortfall() = runTest {
        val live = SwapQuoteStatusData(
            status = status(SwapStatus.INCOMPLETE_DEPOSIT), savedMetadata = saved(SwapStatus.INCOMPLETE_DEPOSIT),
            isLoading = false,
        )
        val harness = harness(live)
        assertNotNull(harness.state().refresh).onClick()
        val failedReport = live.copy(status = null, error = unavailable())
        harness.emit(failedReport)
        runCurrent()
        val failed = harness.state()
        val message = assertNotNull(failed.message)
        assertEquals(message.text, message.visibleText(balancesAvailable = false))
        assertNull(failed.minimumDeposit)
        assertNotNull(failed.primaryButton).onClick()
        assertEquals(2, harness.reloadRequests())
        harness.emit(live.copy(status = status(SwapStatus.SUCCESS)))
        runCurrent()
        assertNull(harness.state().message)
        harness.emit(failedReport.copy(savedMetadata = saved(SwapStatus.PENDING)))
        runCurrent()
        assertNull(harness.state().message)
    }

    @Test
    fun outgoingHeaderUsesTheOutputAssetForSavedAndLiveAmounts() = runTest {
        val saved = saved(
            SwapStatus.PENDING,
            SwapAssetTestFixture.zecSimpleAsset(),
            SwapAssetTestFixture.simpleAsset("USDC", "eth"),
        ).copy(hasFundingReservation = true)
        val harness = harness(SwapQuoteStatusData(isLoading = false, savedMetadata = saved, error = unavailable()))
        assertEquals("USDC", harness.state().transactionHeader.ticker)
        assertEquals(stringResByNumber(OUTPUT), harness.state().transactionHeader.amount)
        val live = status(
            SwapStatus.SUCCESS,
            SwapAssetTestFixture.zecAsset(),
            SwapAssetTestFixture.asset("USDC", "eth"),
            BigDecimal.TEN,
        )
        harness.emit(SwapQuoteStatusData(isLoading = false, status = live))
        runCurrent()
        assertEquals("USDC", harness.state().transactionHeader.ticker)
        assertEquals(stringResByNumber(BigDecimal.TEN), harness.state().transactionHeader.amount)
    }

    @Test
    fun outgoingAttemptShowsLocalFundingRefusalWithoutAnIncomingDepositAction() = runTest {
        val saved = saved(SwapStatus.PENDING).copy(hasFundingReservation = true, fundingNotSubmitted = true)
        val harness = harness(SwapQuoteStatusData(isLoading = false, savedMetadata = saved))
        val displayed = harness.state()
        val fundingNotSent = stringRes(R.string.private_swap_funding_not_sent)

        assertEquals(fundingNotSent, displayed.transactionHeader.title)
        assertEquals(fundingNotSent, displayed.status.pendingLabel)
        assertEquals(Mode.SWAP_FROM_ZEC, displayed.status.mode)
        assertNull(displayed.depositTo)
    }

    @Test
    fun olderSavedPaymentRemainsUnverifiedOffline() = runTest {
        val old = saved(SwapStatus.PENDING).copy(
            mode = SwapMode.EXACT_OUTPUT, recordedStatus = null, unverifiedPayment = true
        )
        val display = harness(SwapQuoteStatusData(isLoading = false, savedMetadata = old)).state()
        assertEquals(stringRes(R.string.private_payment_unverified), display.transactionHeader.title)
        assertEquals(display.transactionHeader.title, display.status.pendingLabel)
    }

    @Test
    fun completedSavedSwapSurvivesTheFirstStatusFailure() = runTest {
        val saved = saved(SwapStatus.SUCCESS)
        val harness = harness(SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = saved))

        assertSaved(harness.state(), saved)
        assertNeutralRetry(harness)
        // A saved output amount alone does not establish a fresh donation basis.
        assertNull(harness.state().donationBasisZec)
    }

    @Test
    fun savedRefundRemainsVisibleWhenStatusCannotRefresh() = runTest {
        for (status in listOf(SwapStatus.REFUNDED, SwapStatus.SUCCESS)) {
            val saved = saved(status).copy(refund = BigDecimal("0.12345678"))
            val details = harness(SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = saved))
            assertNotNull(details.state().refundedAmount)
            val header = details.state().transactionHeader
            if (status == SwapStatus.REFUNDED) {
                assertEquals(stringResByNumber(BigDecimal("0.12345678")), header.amount)
                assertEquals(saved.origin.tokenTicker, header.ticker)
            } else {
                assertEquals(stringResByNumber(OUTPUT), header.amount)
                assertEquals(saved.destination.tokenTicker, header.ticker)
            }
        }
    }

    @Test
    fun manualPayoutCheckKeepsTheWarningAndShowsCompletion() = runTest {
        val report = status(SwapStatus.SUCCESS)
        val warning = co.electriccoin.zcash.ui.common.model.UnconfirmedPayout(report, BigDecimal.TEN)
        val checking = SwapQuoteStatusData(warning, false).beginPayoutCheck()
        val details = harness(checking)
        assertTrue(details.state().warningFirst)
        assertFalse(details.state().showExchangePreview)
        assertEquals(stringRes(R.string.private_swap_refreshing), details.state().infoFooter)
        assertNotNull(details.state().message)
        assertEquals(false, details.state().refresh?.isEnabled)
        details.emit(checking.finishPayoutCheck())
        runCurrent()
        assertNotNull(details.state().message)
        assertNotNull(details.state().infoFooter)
        assertEquals(true, details.state().refresh?.isEnabled)
    }

    @Test
    fun reopenedUnconfirmedPayoutHidesTheQuoteAndKeepsRefreshAndDiagnostics() = runTest {
        val saved = saved(SwapStatus.PROCESSING).copy(payoutUnconfirmed = true)
        val offline = SwapQuoteStatusData(savedMetadata = saved, error = unavailable(), isLoading = false)
        val details = harness(offline)
        val state = details.state()
        assertEquals(stringRes(R.string.private_swap_status_unavailable), state.transactionHeader.amount)
        assertEquals("", state.transactionHeader.ticker)
        assertNotNull(state.message)
        assertNotNull(state.offlineSupport)
        assertNotNull(state.primaryButton).onClick()
        assertEquals(1, details.reloadRequests())
        details.emit(offline.copy(status = status(SwapStatus.SUCCESS), error = null))
        runCurrent()
        assertNull(details.state().message)
        assertEquals(stringResByNumber(OUTPUT), details.state().transactionHeader.amount)
    }

    @Test
    fun aRefundNeverPresentsTheQuotedOutputAsMoneyReceived() = runTest {
        val saved = saved(SwapStatus.REFUNDED)
        val offline = SwapQuoteStatusData(savedMetadata = saved, isLoading = false)
        val details = harness(offline)
        fun checkUnavailable() {
            val header = details.state().transactionHeader
            assertEquals(stringRes(R.string.private_swap_status_unavailable), header.amount)
            assertEquals("", header.ticker)
        }
        checkUnavailable()
        val live = status(SwapStatus.REFUNDED)
        details.emit(offline.copy(status = live))
        runCurrent()
        assertEquals(stringResByNumber(BigDecimal("0.001")), details.state().transactionHeader.amount)
        assertEquals(live.originAsset.tokenTicker, details.state().transactionHeader.ticker)
        assertEquals(true, details.state().showLiveDetails)
        assertEquals(false, details.state().showExchangePreview)
        assertNotNull(details.state().outputDetail.message)
        val zero = status(SwapStatus.REFUNDED)
        every { zero.refundedFormatted } returns BigDecimal.ZERO
        details.emit(offline.copy(status = zero, savedMetadata = saved.copy(refund = BigDecimal.ONE)))
        runCurrent()
        checkUnavailable()
    }

    @Test
    fun idleRefundKeepsRefreshAndDiagnosticsOnlyForThisDeposit() = runTest {
        val refund = saved(SwapStatus.REFUNDED)
        val idle = SwapQuoteStatusData(isLoading = false, savedMetadata = refund)
        val details = harness(idle)
        assertNotNull(details.state().offlineSupport)
        assertNotNull(details.state().refresh).onClick()
        assertEquals(1, details.reloadRequests())
        details.emit(idle.copy(isLoading = true))
        runCurrent()
        assertNull(details.state().refresh)
        details.emit(idle.copy(savedMetadata = refund.copy(depositAddress = "other")))
        runCurrent()
        assertNull(details.state().refresh)
    }

    @Test
    fun explicitlyZeroLiveRefundSupersedesAnOlderSavedAmount() = runTest {
        val saved = saved(SwapStatus.SUCCESS).copy(refund = BigDecimal.ONE)
        val live = status(SwapStatus.SUCCESS)
        every { live.refundedFormatted } returns BigDecimal.ZERO
        val details = harness(SwapQuoteStatusData(status = live, isLoading = false, savedMetadata = saved))
        assertNull(details.state().refundedAmount)
    }

    @Test
    fun swapDatesDistinguishProviderUpdatesFromQuotesAndSavedHistory() = runTest {
        val quote = status(SwapStatus.SUCCESS)
        val latest = status(SwapStatus.SUCCESS)
        every { latest.statusUpdatedAt } returns Instant.ofEpochSecond(3600)
        fun live(report: SwapQuoteStatus) = SwapQuoteStatusData(status = report, isLoading = false)
        val details = harness(live(quote))
        val created = details.state().timestamp
        assertEquals(stringRes(R.string.private_swap_quote_created), created.title)
        details.emit(live(latest))
        runCurrent()
        val updated = details.state().timestamp
        assertEquals(stringRes(R.string.private_swap_provider_update), updated.title)
        assertNotEquals(created.message, updated.message)
        details.emit(SwapQuoteStatusData(savedMetadata = saved(SwapStatus.SUCCESS)))
        runCurrent()
        assertEquals(stringRes(R.string.private_swap_saved_update), details.state().timestamp.title)
        val saved = saved(SwapStatus.REFUNDED).copy(lastDatedReport = latest.statusUpdatedAt)
        details.emit(SwapQuoteStatusData(savedMetadata = saved))
        runCurrent()
        val offline = details.state().timestamp
        assertEquals(stringRes(R.string.private_swap_dated_report), offline.title)
        assertEquals(updated.message, offline.message)
    }

    @Test
    fun refreshingSavedDataKeepsItsAmountAndStatusVisible() = runTest {
        val saved = saved(SwapStatus.PROCESSING)
        val harness = harness(SwapQuoteStatusData(isLoading = true, savedMetadata = saved))

        assertSaved(harness.state(), saved)
        assertEquals(stringRes(R.string.swapToZec_swapProcessing), harness.state().transactionHeader.title)
        assertNull(harness.state().primaryButton)
    }

    @Test
    fun aFailedRefreshRetainsTheLastLiveOutputAndRecipient() = runTest {
        val live = status(SwapStatus.SUCCESS)
        val harness = harness(SwapQuoteStatusData(status = live, isLoading = false))
        val previous = harness.state()

        harness.emit(SwapQuoteStatusData(status = live, isLoading = false, error = unavailable()))
        runCurrent()

        assertEquals(previous.transactionHeader, harness.state().transactionHeader)
        assertEquals(stringResByAddress("test-zec-recipient", Ellipsize.NONE), previous.recipient.message)
        assertEquals(previous.recipient.message, harness.state().recipient.message)
        assertNotNull(previous.recipient.onClick).invoke()
        verify(exactly = 0) { harness.clipboard(any()) }
        assertNotNull(harness.state().recipient.onClick).invoke()
        harness.vm.captureDetailVisit = { "detail" to { false } }
        assertNotNull(harness.state().recipient.onClick).invoke()
        verify(exactly = 1) { harness.clipboard("test-zec-recipient") }
        assertEquals(SwapStatus.SUCCESS, harness.state().status.status)
        assertEquals(stringResByNumber(OUTPUT), harness.state().transactionHeader.amount)
        assertNull(harness.state().errorFooter)
        assertNotNull(harness.state().infoFooter)
        assertNeutralRetry(harness)
    }

    @Test
    fun retryRequestsReloadAndCanRecoverToLiveStatus() = runTest {
        val harness = harness(
            SwapQuoteStatusData(isLoading = false, error = unavailable(), savedMetadata = saved(SwapStatus.PENDING))
        )

        assertNotNull(harness.state().primaryButton).onClick()
        verify(exactly = 1) { harness.reload.requestReload() }
        harness.emit(SwapQuoteStatusData(status = status(SwapStatus.SUCCESS), isLoading = false))
        runCurrent()

        assertEquals(SwapStatus.SUCCESS, harness.state().status.status)
        assertNull(harness.state().errorFooter)
        assertNull(harness.state().infoFooter)
        assertNull(harness.state().primaryButton)
    }

    @Test
    fun savedIncomingSwapsKeepTheirOutputAndRecoverAfterARefreshFailure() = runTest {
        val zec = SwapCatalogTestFixture.nativeZec
        val executedOutput = BigDecimal("1.23456788")
        for (origin in SwapCatalogTestFixture.externalAssets) {
            val assetId = origin.assetId
            val saved = saved(
                SwapStatus.PROCESSING,
                SwapCatalogTestFixture.simple(origin),
                SwapCatalogTestFixture.simple(zec),
            )
            val loading = SwapQuoteStatusData(isLoading = true, savedMetadata = saved)
            val harness = harness(loading)

            val refreshing = harness.state(assetId)
            assertSaved(refreshing, saved, assetId)
            assertEquals(stringRes(R.string.private_swap_refreshing), refreshing.infoFooter, assetId)
            assertNull(refreshing.primaryButton, assetId)

            harness.emit(loading.copy(isLoading = false, error = unavailable()))
            runCurrent()

            val failedRefresh = harness.state(assetId)
            assertSaved(failedRefresh, saved, assetId)
            assertEquals(stringRes(R.string.private_swap_refresh_unavailable), failedRefresh.infoFooter, assetId)
            val retry = assertNotNull(failedRefresh.primaryButton, assetId)
            assertEquals(
                stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                retry.text,
                assetId,
            )
            assertEquals(ButtonStyle.SECONDARY, retry.style, assetId)
            retry.onClick()
            assertEquals(1, harness.reloadRequests(), assetId)

            harness.emit(
                loading.copy(status = status(SwapStatus.SUCCESS, origin, zec, executedOutput), isLoading = false)
            )
            runCurrent()

            val recovered = harness.state(assetId)
            assertEquals(SwapStatus.SUCCESS, recovered.status.status, assetId)
            assertEquals(stringRes(R.string.swapAndPay_status), recovered.status.title, assetId)
            assertEquals(stringResByNumber(executedOutput), recovered.transactionHeader.amount, assetId)
            assertEquals(origin.tokenIcon, recovered.transactionHeader.icons.first(), assetId)
            assertEquals(true, recovered.showExchangePreview, assetId)
            val quoteOrigin = assertNotNull(recovered.quoteHeader.from, assetId)
            assertEquals(origin.tokenIcon, quoteOrigin.bigIcon, assetId)
            assertEquals(origin.chainIcon, quoteOrigin.smallIcon, assetId)
            val quoteDestination = assertNotNull(recovered.quoteHeader.to, assetId)
            assertEquals(stringRes(zec.tokenTicker), quoteDestination.token, assetId)
            assertEquals(stringResByNumber(executedOutput), quoteDestination.amount, assetId)
            assertNull(recovered.errorFooter, assetId)
            assertNull(recovered.infoFooter, assetId)
            assertNull(recovered.primaryButton, assetId)
            harness.close()
        }
    }

    @Test
    fun unknownSwapKeepsTheLookupErrorAndRetry() = runTest {
        val harness = harness(SwapQuoteStatusData(isLoading = false, error = unavailable()))

        assertNull(harness.state().depositTo)
        assertNull(harness.state().status.status)
        assertNull(harness.state().transactionHeader.amount)
        assertNotNull(harness.state().errorFooter)
        assertNotNull(harness.state().primaryButton).onClick()
        verify(exactly = 1) { harness.reload.requestReload() }
    }

    @Test
    fun failedExpiredAndRefundedSwapsAllowRefreshAndDiagnostics() = runTest {
        for ((settlement, type) in listOf(
            SwapStatus.EXPIRED to ZashiMessageState.Type.ERROR,
            SwapStatus.FAILED to ZashiMessageState.Type.ERROR,
            SwapStatus.REFUNDED to ZashiMessageState.Type.WARNING,
        )) {
            val harness = harness(SwapQuoteStatusData(status = status(settlement), isLoading = false))

            assertEquals(settlement, harness.state().status.status)
            assertEquals(type, assertNotNull(harness.state().message).type)
            assertEquals(
                stringRes(R.string.reportSwap_title),
                assertNotNull(harness.state().primaryButton).text,
            )
            val refresh = assertNotNull(harness.state().refresh)
            assertEquals(stringRes(R.string.private_refresh_swap), refresh.text)
            refresh.onClick()
            assertEquals(1, harness.reloadRequests())
            val route = harness.supportRoute(assertNotNull(harness.state().primaryButton))
            val delivered = assertIs<NavigationCommand.Forward>(route())
            assertEquals(listOf(SwapSupportArgs(DEPOSIT)), delivered.routes)
            harness.emit(SwapQuoteStatusData(status = status(SwapStatus.SUCCESS), isLoading = false))
            runCurrent()
            assertNull(route())
        }
    }

    @Test
    fun backRemainsAvailableWhileTheFirstStatusRequestIsLoading() = runTest {
        val harness = harness(SwapQuoteStatusData(isLoading = true))

        harness.state().onBack()

        verify(exactly = 1) { harness.router.back() }
        assertNull(harness.state().errorFooter)
    }

    private fun assertSaved(state: SwapDetailState, saved: TransactionSwapMetadata, assetId: String? = null) {
        assertEquals(saved.status, state.status.status, assetId)
        assertEquals(stringRes(R.string.private_swap_saved_status), state.status.title, assetId)
        assertEquals(stringResByNumber(saved.amountOutFormatted), state.transactionHeader.amount, assetId)
        assertEquals(saved.origin.tokenIcon, state.transactionHeader.icons.first(), assetId)
        assertNull(state.errorFooter, assetId)
    }

    private fun assertNeutralRetry(harness: SwapReceiptHarness) {
        assertNotEquals(ButtonStyle.DESTRUCTIVE1, assertNotNull(harness.state().primaryButton).style)
    }
}

internal data class SwapReceiptHarness(
    val vm: SwapDetailVM,
    val upstream: MutableStateFlow<SwapData>,
    val reload: ReloadHandle,
    val router: NavigationRouter,
    val collector: Job,
    val clipboard: CopyToClipboardUseCase,
    val reloadRequests: () -> Int,
) {
    fun state(assetId: String? = null): SwapDetailState = assertNotNull(vm.state.value, assetId)
    fun emit(data: SwapQuoteStatusData) {
        upstream.value = SwapData(data, reload)
    }

    fun supportRoute(button: co.electriccoin.zcash.ui.design.component.ButtonState): () -> NavigationCommand? {
        val entry = mockk<NavBackStackEntry> { every { id } returns "detail" }
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(commands)) } returns Unit
        button.onClick()
        val pending = commands.single()(entry) as? NavigationCommand.FromEntry
        return { pending?.resolve(entry) }
    }

    fun close() {
        collector.cancel()
        vm.viewModelScope.cancel()
    }
}

private fun saved(
    status: SwapStatus,
    origin: SimpleSwapAsset = SwapAssetTestFixture.simpleAsset(),
    destination: SimpleSwapAsset = SwapAssetTestFixture.zecSimpleAsset(),
) = TransactionSwapMetadata(
    depositAddress = DEPOSIT,
    provider = "test-provider",
    totalFees = Zatoshi(0),
    totalFeesUsd = BigDecimal.ZERO,
    lastUpdated = Instant.EPOCH,
    origin = origin,
    destination = destination,
    mode = SwapMode.EXACT_INPUT,
    recordedStatus = status,
    amountOutFormatted = OUTPUT,
)

private fun status(
    value: SwapStatus,
    origin: SwapAsset = SwapAssetTestFixture.asset(),
    destination: SwapAsset = SwapAssetTestFixture.zecAsset(),
    output: BigDecimal = OUTPUT,
): SwapQuoteStatus = mockk {
    every { originAsset } returns origin
    every { destinationAsset } returns destination
    every { depositAddress } returns mockk { every { address } returns DEPOSIT }
    every { destinationAddress } returns mockk { every { address } returns "test-zec-recipient" }
    every { timestamp } returns Instant.EPOCH
    every { statusUpdatedAt } returns null
    every { status } returns value
    every { isSlippageRealized } returns false
    every { maxSlippage } returns BigDecimal.ONE
    every { amountOutFormatted } returns output
    every { amountInFormatted } returns BigDecimal.ONE
    every { amountInUsd } returns BigDecimal("30")
    every { amountOutUsd } returns BigDecimal("29")
    every { quotedAmountOut } returns OUTPUT
    every { minimumAmountIn } returns BigDecimal("0.99")
    every { quotedAmountIn } returns BigDecimal.ONE
    every { depositedAmountFormatted } returns BigDecimal("0.9")
    every { deadline } returns kotlin.time.Instant.fromEpochSeconds(0)
    every { executedAmountOut } returns output.takeIf { value == SwapStatus.SUCCESS }
    every { originTransactionIds } returns emptyList()
    every { destinationTransactionIds } returns emptyList()
    every { refundedFormatted } returns BigDecimal("0.001").takeIf { value == SwapStatus.REFUNDED }
}

private fun unavailable() = IllegalStateException("Status refresh unavailable")

private const val DEPOSIT = "test-btc-deposit"
private val OUTPUT = BigDecimal("1.23456789")
