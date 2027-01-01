package co.electriccoin.zcash.ui.screen.transactionhistory

import androidx.lifecycle.ViewModelStore
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.mapper.ActivityMapper
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.ActivityData
import co.electriccoin.zcash.ui.common.usecase.ActivityResults
import co.electriccoin.zcash.ui.common.usecase.GetFilteredActivitiesUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionFiltersUseCase
import co.electriccoin.zcash.ui.common.usecase.UpdateSwapActivityMetadataUseCase
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailArgs
import co.electriccoin.zcash.ui.screen.transactionhistory.widget.ActivityWidgetState
import co.electriccoin.zcash.ui.screen.transactionhistory.widget.ActivityWidgetVM
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityHistoryVMTest {
    @Test
    fun datesUseTheSameLocalMidnightEvenWhenTheClockMovesBack() {
        val now = ZonedDateTime.parse("2027-01-01T00:01:00+02:00")
        val yesterday = now.minusMinutes(2).toInstant()
        val tomorrow = now.plusDays(1)
        val mapper = ActivityMapper()
        assertEquals(stringRes(R.string.activity_date_unknown) to "undated", activityDateGroup(null, now))
        assertEquals(null, mapper.getSubtitle(null, now))
        assertEquals("today", activityDateGroup(now.toInstant(), now).second)
        assertEquals(stringRes(R.string.filter_today), mapper.getSubtitle(now.toInstant(), now))
        assertEquals("yesterday", activityDateGroup(yesterday, now).second)
        assertEquals(stringRes(R.string.filter_yesterday), mapper.getSubtitle(yesterday, now))
        assertEquals("2027-01", activityDateGroup(tomorrow.toInstant(), now).second)
        assertEquals(
            co.electriccoin.zcash.ui.design.util.stringResByDateTime(tomorrow, useFullFormat = true),
            mapper.getSubtitle(tomorrow.toInstant(), now)
        )
        assertEquals("previous_7_days", activityDateGroup(now.minusDays(7).toInstant(), now).second)
        assertEquals("previous_30_days", activityDateGroup(now.minusDays(8).toInstant(), now).second)
    }

    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val updateMetadata = mockk<UpdateSwapActivityMetadataUseCase>(relaxed = true)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkObject(FiatCurrency.USD)
        every { FiatCurrency.USD.symbol } returns "$"
    }

    @AfterTest
    fun tearDown() {
        store.clear()
        unmockkObject(FiatCurrency.USD)
        Dispatchers.resetMain()
    }

    @Test
    fun incomingShortDepositIsVisibleBeforeOpeningTheReceipt() = runTest(dispatcher) {
        assertIncoming(
            SwapStatus.INCOMPLETE_DEPOSIT,
            R.string.swapAndPay_status_incompleteDeposit,
            R.drawable.ic_transaction_receive_pending,
            StringResourceColor.PRIMARY
        )
    }

    @Test
    fun incomingPendingSwapShowsReceivingProgressAndOpensSwapDetails() = runTest(dispatcher) {
        assertIncoming(
            SwapStatus.PENDING,
            R.string.transaction_history_swapping,
            R.drawable.ic_transaction_receive_pending,
            StringResourceColor.PRIMARY
        )
    }

    @Test
    fun incomingCompletedSwapShowsReceivedFundsAndOpensSwapDetails() = runTest(dispatcher) {
        assertIncoming(
            SwapStatus.SUCCESS,
            R.string.swapStatus_swapped,
            R.drawable.ic_transaction_received,
            StringResourceColor.PRIMARY
        )
    }

    @Test
    fun incomingFailedSwapKeepsFailureVisibleAndOpensSwapDetails() = runTest(dispatcher) {
        assertIncoming(
            SwapStatus.FAILED,
            R.string.swapStatus_swapFailed,
            R.drawable.ic_transaction_receive_failed,
            StringResourceColor.NEGATIVE
        )
    }

    @Test
    fun incomingRefundedSwapKeepsRefundVisibleAndOpensSwapDetails() = runTest(dispatcher) {
        assertIncoming(
            SwapStatus.REFUNDED,
            R.string.swapStatus_swapRefunded,
            R.drawable.ic_transaction_receive_failed,
            StringResourceColor.NEGATIVE
        )
    }

    @Test
    fun outgoingStandaloneSwapUsesTheWrappedAssetTicker() = runTest(dispatcher) {
        val depositAddress = "fixture-outgoing-deposit"
        val amount = BigDecimal("1.23456789")
        val wrappedZec = SwapAssetTestFixture.simpleAsset(tokenTicker = "zec", chainTicker = "sol")
        val swap = TransactionSwapMetadata(
            depositAddress = depositAddress,
            provider = "near",
            totalFees = Zatoshi(10_000),
            totalFeesUsd = BigDecimal("0.01"),
            lastUpdated = Instant.EPOCH,
            origin = SwapAssetTestFixture.zecSimpleAsset(),
            destination = wrappedZec,
            mode = SwapMode.FLEX_INPUT,
            recordedStatus = SwapStatus.PENDING,
            amountOutFormatted = amount,
            fundingNotSubmitted = true,
            hasFundingReservation = true,
        )

        val row = row(ActivityData.BySwap(swap))

        assertEquals(stringRes(R.string.private_swap_funding_not_sent), row.title)
        assertEquals(R.drawable.ic_transaction_send_pending, row.bigIcon)
        val value = assertIs<StyledStringResource.ByStringResource>(row.value)
        assertEquals(stringResByCurrencyNumber(amount, wrappedZec.tokenTicker), value.resource)
        row.onClick()
        verify(exactly = 1) { router.forward(SwapDetailArgs(depositAddress)) }
    }

    @Test
    fun ordinaryOutgoingTransactionKeepsDebitAmountAndOpensTransactionDetails() = runTest(dispatcher) {
        val overview = mockk<TransactionOverview> {
            every { minedHeight } returns null
            every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED
        }
        val transaction = SendTransaction.Success(
            id = TransactionId.new(ByteArray(32) { 1 }),
            amount = Zatoshi(123_456_789),
            timestamp = Instant.EPOCH,
            memoCount = 0,
            fee = Zatoshi(10_000),
            transactionOutputs = emptyList(),
            overview = overview,
            recipient = "fixture-recipient"
        )
        val activity = ActivityData.ByTransaction(transaction, TransactionMetadata(false, true, null, null))
        val row = row(activity)

        assertEquals(transaction.id.txIdString(), row.key)
        assertEquals(stringRes(R.string.transaction_sent), row.title)
        assertEquals(R.drawable.ic_transaction_sent, row.bigIcon)
        val value = assertIs<StyledStringResource.ByStringResource>(row.value)
        assertEquals(stringRes("- ") + stringRes(transaction.amount), value.resource)
        assertEquals(StringResourceColor.PRIMARY, value.style.color)

        row.onClick()
        verify(exactly = 1) { router.forward(TransactionDetailArgs(transaction.id.txIdString())) }
        confirmVerified(router)
    }

    private suspend fun assertIncoming(status: SwapStatus, title: Int, icon: Int, color: StringResourceColor) {
        val swap = TransactionSwapMetadata(
            depositAddress = "fixture-incoming-deposit",
            provider = "near",
            totalFees = Zatoshi(10_000),
            totalFeesUsd = BigDecimal("0.01"),
            lastUpdated = Instant.EPOCH,
            origin = SwapAssetTestFixture.simpleAsset(),
            destination = SwapAssetTestFixture.zecSimpleAsset(),
            mode = SwapMode.FLEX_INPUT,
            recordedStatus = status,
            refund = BigDecimal("0.0123").takeIf { status == SwapStatus.REFUNDED },
            amountOutFormatted = BigDecimal("1.23456789")
        )
        val activity = ActivityData.BySwap(swap)
        val row = row(activity)

        assertEquals(swap.depositAddress, row.key)
        assertEquals(stringRes(title), row.title)
        assertEquals(icon, row.bigIcon)
        assertFalse(row.isUnread)
        assertFalse(row.isShielded)
        val value = assertIs<StyledStringResource.ByStringResource>(row.value)
        val expected = if (status == SwapStatus.REFUNDED) {
            stringResByCurrencyNumber(BigDecimal("0.0123"), swap.origin.tokenTicker)
        } else {
            stringResByCurrencyNumber(BigDecimal("1.23456789"), CURRENCY_TICKER)
        }
        assertEquals(expected, value.resource)
        assertEquals(color, value.style.color)

        row.onClick()
        verify(exactly = 1) { router.forward(SwapDetailArgs(swap.depositAddress)) }
        confirmVerified(router)
        row.onDisplayed()
        io.mockk.coVerify(exactly = 1) { updateMetadata(activity) }
    }

    @Test
    fun historyAndHomeReleaseRowsOnceObservationStops() = runTest(dispatcher) {
        val activity = ActivityData.BySwap(
            TransactionSwapMetadata(
                "sample", "near", Zatoshi(0), BigDecimal.ZERO, Instant.EPOCH,
                SwapAssetTestFixture.simpleAsset(), SwapAssetTestFixture.zecSimpleAsset(),
                SwapMode.FLEX_INPUT, SwapStatus.PENDING, BigDecimal.ONE,
            )
        )
        val history = history(activity)
        displayed(history)
        val home = ActivityWidgetVM(
            getActivities = mockk { every { observe() } returns flowOf(ActivityResults(listOf(activity))) },
            getWalletRestoringState = mockk {
                every { observe() } returns kotlinx.coroutines.flow.MutableStateFlow(WalletRestoringState.NONE)
            },
            activityMapper = ActivityMapper(),
            navigationRouter = router,
            restoreTimestampDataSource = mockk { coEvery { getOrCreate() } returns Instant.EPOCH },
            navigateToReceive = mockk(),
            updateSwapActivityMetadata = updateMetadata,
        )
        store.put("home", home)
        home.state.filterIsInstance<ActivityWidgetState.Data>().first()
        testScheduler.advanceTimeBy(cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds)
        testScheduler.runCurrent()
        // The stop timer is virtual, but flowOn must finish cancelling its real worker before replay resets.
        // Reading value keeps the subscription count at zero throughout teardown.
        withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                while (history.state.value !is ActivityHistoryState.Loading) delay(1)
            }
        }
        assertIs<ActivityHistoryState.Loading>(history.state.value)
        assertIs<ActivityWidgetState.Loading>(home.state.value)
    }

    private fun history(activity: ActivityData): ActivityHistoryVM {
        val filters = TransactionFilterRepositoryImpl()
        val activities = mockk<GetFilteredActivitiesUseCase> {
            every { observe() } returns flowOf(ActivityResults(listOf(activity)))
        }
        val restoreTimestamp = mockk<RestoreTimestampDataSource> {
            coEvery { getOrCreate() } returns Instant.EPOCH
        }
        val vm = ActivityHistoryVM(
            getFilteredActivities = activities,
            getTransactionFilters = GetTransactionFiltersUseCase(filters),
            transactionFilterRepository = filters,
            applyTransactionFulltextFilters = mockk(relaxed = true),
            activityMapper = ActivityMapper(),
            navigationRouter = router,
            resetTransactionFilters = mockk(relaxed = true),
            restoreTimestampDataSource = restoreTimestamp,
            updateSwapActivityMetadata = updateMetadata
        )
        store.put("history", vm)
        return vm
    }

    private suspend fun row(activity: ActivityData) = displayed(history(activity))

    private suspend fun displayed(vm: ActivityHistoryVM): ActivityState {
        // The VM explicitly maps on Dispatchers.Default. Bound that real dispatcher without
        // advancing a virtual timeout ahead of its work.
        val state = withContext(Dispatchers.Default) {
            withTimeout(10_000) { vm.state.filterIsInstance<ActivityHistoryState.Data>().first() }
        }
        return state.items.filterIsInstance<ActivityHistoryItem.Activity>().single().state
    }
}
