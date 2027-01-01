package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.DynamicSimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.repository.MemoMatches
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionRepositoryImpl
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import co.electriccoin.zcash.ui.common.repository.reportedTransactionHashes
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GetFilteredActivitiesUseCaseTest {
    private fun GetFilteredActivitiesUseCase.observeRows() = observe().map { it.rows }.distinctUntilChanged()

    private val activity =
        ActivityData.BySwap(
            mockk<TransactionSwapMetadata> {
                every { destination } returns mockk<DynamicSimpleSwapAsset> { every { tokenTicker } returns "BTC" }
                every { origin } returns mockk<DynamicSimpleSwapAsset> { every { tokenTicker } returns "LTC" }
                every { mode } returns co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
                every { status } returns SwapStatus.SUCCESS
                every { outgoingStatus(any(), null) } returns SwapStatus.SUCCESS
                every { lastUpdated } returns Instant.EPOCH
                every { depositAddress } returns "synthetic-deposit"
                every { approvedRecipientHash } returns null
                every { approvedRefundHash } returns null
                every { reportedIdHashes } returns emptyList()
                every { amountOutFormatted } returns BigDecimal("1.23456789")
                every { totalFeesUsd } returns BigDecimal.ZERO
            }
        )

    @Test
    fun pendingFilterIncludesShortDepositsAndUsesTheLinkedPaymentOutcome() = runTest {
        val payment = mockk<SendTransaction.Pending> { every { timestamp } returns null }
        val plain = ActivityData.ByTransaction(payment, TransactionMetadata(false, true, null, null))
        val linked = ActivityData.ByTransaction(payment, TransactionMetadata(false, true, null, activity.swap))
        val filters = TransactionFilterRepositoryImpl()
        val result = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(ActivityResults(listOf(plain, linked, activity))) },
            filters, mockk(), mockk(), mockk(), RuntimeEnvironment.getApplication(), preferences(),
        )
        filters.apply(listOf(TransactionFilter.PENDING))
        assertEquals(listOf(plain), result.observeRows().first())
        filters.apply(listOf(TransactionFilter.PENDING, TransactionFilter.SWAP))
        every { activity.swap.status } returns SwapStatus.INCOMPLETE_DEPOSIT
        assertEquals(listOf(activity), result.observeRows().first())
        every { activity.swap.outgoingStatus(any(), null) } returns SwapStatus.PROCESSING
        assertEquals(listOf(linked, activity), result.observeRows().first())
        every { activity.swap.status } returns SwapStatus.REFUNDED
        every { activity.swap.outgoingStatus(any(), null) } returns SwapStatus.PENDING
        every { activity.swap.fundingNotSubmitted } returns true
        assertEquals(emptyList<ActivityData>(), result.observeRows().first())
        every { activity.swap.fundingNotSubmitted } returns false
        assertEquals(listOf(linked), result.observeRows().first())
    }

    @Test
    fun searchUsesTheDisplayedAsset() = runTest {
        assertEquals(listOf(activity), filteredActivities("1.23456789 btc"))
        assertTrue(filteredActivities("ZEC").isEmpty())
        every { activity.swap.destination } returns mockk<ZecSimpleSwapAsset> {
            every { tokenTicker } returns CURRENCY_TICKER
        }
        assertEquals(listOf(activity), filteredActivities(CURRENCY_TICKER))
        assertTrue(filteredActivities("btc").isEmpty())
    }

    @Test
    fun searchFindsAnIncompleteDepositByOriginOrDisplayedStatus() = runTest {
        every { activity.swap.status } returns SwapStatus.INCOMPLETE_DEPOSIT
        assertEquals(listOf(activity), filteredActivities("ltc"))
        assertEquals(listOf(activity), filteredActivities("incomplete"))
        assertTrue(filteredActivities("swapping").isEmpty())
    }

    @Test
    fun searchMatchesTheRefundInsteadOfTheUnpaidQuote() = runTest {
        every { activity.swap.status } returns SwapStatus.REFUNDED
        every { activity.swap.origin } returns mockk<DynamicSimpleSwapAsset> { every { tokenTicker } returns "LTC" }
        every { activity.swap.refund } returns BigDecimal("0.001234")
        assertEquals(listOf(activity), filteredActivities("0.001234 ltc"))
        assertTrue(filteredActivities("1.23456789").isEmpty())
        every { activity.swap.refund } returns null
        assertTrue(filteredActivities("0.001234").isEmpty())
    }

    @Test
    fun incomingSwapMatchesReceivedAmount() =
        runTest {
            assertEquals(listOf(activity), filteredActivities("1.23456789"))
        }

    @Test
    fun incomingSwapDoesNotMatchUnrelatedUsdFee() =
        runTest {
            assertTrue(filteredActivities("0.00").isEmpty())
        }

    @Test
    fun stalledContactsCannotHideKnownMatchesOrBlockUnrelatedFilters() = kotlinx.coroutines.runBlocking {
        // The search runs on Default. Keep its progress delay on the same real clock.
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32) { it.toByte() })
                every { memoCount } returns 1
                every { amount } returns Zatoshi(1000)
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
                every { recipient } returns "recipient"
            },
            TransactionMetadata(true, false, "note", null)
        )
        val filters = TransactionFilterRepositoryImpl()
        val id = row.transaction.id
        val repo = mockk<TransactionRepository> {
            every { observeTransactionsByMemo(any()) } returns flowOf(MemoMatches(emptySet()))
            every { observeTransactionsByMemo("memo") } returns flowOf(MemoMatches(setOf(id)))
        }
        var retries = 0
        val partial = ActivityResults(listOf(row), retryHistory = { retries++ })
        val useCase = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(partial) },
            filters, repo, mockk(), mockk { every { contacts } returns flowOf(null) },
            RuntimeEnvironment.getApplication(), preferences()
        )
        val hash = id.txIdString().uppercase()
        for (text in listOf("recipient", "memo", "note", hash, hash.take(8), hash.takeLast(8), hash.substring(8, 16))) {
            filters.applyFulltext(text)
            assertEquals(listOf(row), useCase.observeRows().filterNotNull().first())
        }
        filters.apply(listOf(TransactionFilter.RECEIVED))
        val empty = useCase.observe().first()
        assertEquals(emptyList<ActivityData>(), empty.rows)
        checkNotNull(empty.retryHistory).invoke()
        assertEquals(1, retries)
    }

    @Test
    fun failedMemoQueryKeepsNonMemoResultsAndRetriesOnlyOnRequest() = runTest {
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32))
                every { recipient } returns "recipient"
                every { memoCount } returns 1
                every { amount } returns Zatoshi(1000)
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
            },
            TransactionMetadata(true, false, null, null)
        )
        val filters = TransactionFilterRepositoryImpl().apply { applyFulltext("BTC") }
        var attempts = 0
        val sdk = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("unmatched") } returns kotlinx.coroutines.flow.flow {
                throw kotlinx.coroutines.CancellationException("lookup interrupted")
            }
            coEvery { getTransactionsByMemoSubstring("BTC") } answers {
                if (++attempts == 1) throw java.io.IOException()
                flowOf(listOf(row.transaction.id))
            }
        }
        val repo = TransactionRepositoryImpl(
            mockk { every { selectedAccount } returns flowOf(null) },
            mockk { every { synchronizer } returns MutableStateFlow(sdk) },
        )
        val results = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(ActivityResults(listOf(row, activity))) },
            filters, repo, mockk(), mockk { every { contacts } returns flowOf(null) },
            RuntimeEnvironment.getApplication(), preferences()
        ).observe().produceIn(backgroundScope)
        var result = results.receive()
        while (result.retryMemoSearch == null) result = results.receive()
        assertEquals(listOf(activity), result.rows)
        assertEquals(false, result.searchPending)
        val retry = requireNotNull(result.retryMemoSearch)
        repeat(2) { retry() }
        while (result.rows?.size != 2) result = results.receive()
        assertEquals(null, result.retryMemoSearch)
        assertEquals(2, attempts)

        filters.applyFulltext("unmatched")
        val failed = withContext(Dispatchers.Default) {
            requireNotNull(kotlinx.coroutines.withTimeoutOrNull(5_000) {
                results.receiveAsFlow().first { it.retryMemoSearch != null }
            }) { "Interrupted memo search must offer a retry" }
        }
        assertEquals(emptyList<ActivityData>(), failed.rows)
        assertEquals(false, failed.searchPending)
    }

    @Test
    fun slowMemoLookupReplacesPreviousMatchesAndKeepsKnownResultsVisible() = runTest {
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32))
                every { recipient } returns null
                every { memoCount } returns 1
                every { amount } returns Zatoshi(1000)
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
            },
            TransactionMetadata(true, false, null, null)
        )
        val filters = TransactionFilterRepositoryImpl().apply { applyFulltext("BTC") }
        val memos = kotlinx.coroutines.flow.MutableSharedFlow<List<TransactionId>>(replay = 1)
        val useCase = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(ActivityResults(listOf(row, activity))) },
            filters,
            mockk { every { observeTransactionsByMemo(any()) } returns memos.map { MemoMatches(it.toSet()) } },
            mockk(), mockk { every { contacts } returns flowOf(emptyList()) },
            RuntimeEnvironment.getApplication(), preferences()
        )
        val results = useCase.observe().produceIn(backgroundScope)
        assertEquals(ActivityResults(listOf(activity)), results.receive())
        assertEquals(ActivityResults(listOf(activity), searchPending = true), results.receive())
        filters.applyFulltext("memo")
        assertEquals(ActivityResults(null), results.receive())
        assertEquals(ActivityResults(emptyList(), searchPending = true), results.receive())
        memos.emit(listOf(row.transaction.id))
        assertEquals(ActivityResults(listOf(row)), results.receive())
        memos.emit(emptyList())
        assertEquals(ActivityResults(emptyList()), results.receive())
    }

    @Test
    fun largeHistoryUsesOneRestoreReadAndOnlySearchesContactsOnDemand() = runTest {
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { memoCount } returns 1
                every { amount } returns Zatoshi(1000)
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
                every { id } returns TransactionId.new(ByteArray(32))
                every { recipient } returns "recipient"
            },
            TransactionMetadata(true, false, "note", null)
        )
        val rows = List(500) { row }
        val filters = TransactionFilterRepositoryImpl()
        val restored = mockk<RestoreTimestampDataSource> { coEvery { getOrCreate() } returns Instant.EPOCH }
        val book = MutableStateFlow<List<EnhancedABContact>?>(null)
        val contacts = mockk<AddressBookRepository> { every { this@mockk.contacts } returns book }
        val transactions = mockk<TransactionRepository> {
            every { observeTransactionsByMemo("ali") } returns flowOf(MemoMatches(emptySet()))
        }
        val useCase = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(ActivityResults(rows + activity)) },
            filters, transactions, restored, contacts, RuntimeEnvironment.getApplication(), preferences()
        )
        filters.applyFulltext("al")
        assertEquals(rows + activity, useCase.observeRows().filterNotNull().first())
        coVerify(exactly = 0) { restored.getOrCreate() }
        verify(exactly = 0) { contacts.contacts }
        filters.apply(listOf(TransactionFilter.SENT, TransactionFilter.RECEIVED, TransactionFilter.UNREAD))
        filters.applyFulltext(" ali ")
        val results = useCase.observe().produceIn(backgroundScope)
        assertEquals(null, results.receive().rows)
        val pending = results.receive()
        assertEquals(true, pending.searchPending)
        assertEquals(emptyList<ActivityData>(), pending.rows)
        book.value = listOf(
            mockk {
                every { contact.chain } returns null
                every { name } returns "Alice"
                every { address } returns "recipient"
            }
        )
        assertEquals(ActivityResults(rows), results.receive())
        coVerify(exactly = 1) { restored.getOrCreate() }
        verify(exactly = 1) { contacts.contacts }
    }

    @Test
    fun visibleFailureTitlesAreSearchable() = runTest {
        checkFailures("failed")
    }

    @Test
    @Config(qualifiers = "es")
    fun visibleFailureTitlesAreSearchableInSpanish() = runTest {
        checkFailures("Error")
    }

    private suspend fun checkFailures(query: String) {
        val id = TransactionId.new(ByteArray(32))
        val metadata = TransactionMetadata(false, true, null, null)
        val shield = ShieldTransaction.Failed(id, Zatoshi(1000), 0, Instant.EPOCH, emptyList(), null, mockk(), null)
        val row = ActivityData.ByTransaction(shield, metadata)
        val migration = SendTransaction.Failed(
            id, Zatoshi(1000), Instant.EPOCH, 0, null, emptyList(),
            mockk { every { zip318Kind } returns Zip318Kind.TRANSFER }, null
        )
        val transfer = ActivityData.ByTransaction(migration, metadata)
        assertEquals(listOf(row), filteredActivities(query, row, hidden = true))
        assertEquals(listOf(transfer), filteredActivities(query, transfer))
        val rejected = shield.copy(rejection = cash.z.ecc.android.sdk.model.SubmitRejection.INVALID)
        val invalid = ActivityData.ByTransaction(rejected, metadata)
        assertTrue(filteredActivities(query, invalid).isEmpty())
        val title = RuntimeEnvironment.getApplication().getString(co.electriccoin.zcash.ui.R.string.rejected_invalid)
        assertEquals(listOf(invalid), filteredActivities(title, invalid))
    }

    @Test
    fun swapAddressSearchNeedsAnExactSavedMatchAndVisibleBalances() = runTest {
        val refund = "ExampleRefundAddress"
        assertTrue(filteredActivities(refund).isEmpty())
        every { activity.swap.approvedRefundHash } returns paymentRecipientHash(refund)
        assertEquals(listOf(activity), filteredActivities(" $refund "))
        assertTrue(filteredActivities(refund.lowercase()).isEmpty())
        assertTrue(filteredActivities(refund.dropLast(1)).isEmpty())
        assertTrue(filteredActivities(refund, hidden = true).isEmpty())
    }

    @Test
    fun fundedSwapsRemainSearchableByDepositAndDestinationAfterLinking() = runTest {
        val linked = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32))
                every { memoCount } returns 0
                every { recipient } returns null
                every { amount } returns Zatoshi(123_456_000_000L)
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
            },
            TransactionMetadata(false, true, null, activity.swap),
        )
        val recipient = "ExamplePayoutAddress"
        every { activity.swap.approvedRecipientHash } returns paymentRecipientHash(recipient)
        for (query in listOf("synthetic-deposit", "bTc", "1234.56", "1,234.56", recipient)) {
            assertEquals(listOf(linked), filteredActivities(query, linked))
        }
        for (query in listOf("1.234,56", "1234,56", "1 234,56")) {
            assertEquals(listOf(linked), filteredActivities(query, linked))
            assertTrue(filteredActivities(query, linked, hidden = true).isEmpty())
        }
        assertTrue(filteredActivities("1.23,4,56", linked).isEmpty())
        assertTrue(filteredActivities("1.23456789", linked).isEmpty())
        every { activity.swap.outgoingStatus(any(), null) } returns SwapStatus.PROCESSING
        every { activity.swap.payoutUnconfirmed } returns true
        assertEquals(listOf(linked), filteredActivities("unconfirmed", linked))
        assertTrue(filteredActivities("swapped", linked).isEmpty())
    }

    @Test
    fun hidingBalancesRemovesAmountMatchesFromAnOpenSearchButKeepsStatusAndAssetSearch() = runTest {
        val hidden = MutableStateFlow(true)
        val filters = TransactionFilterRepositoryImpl().apply { applyFulltext("1.23456789") }
        val results = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(ActivityResults(listOf(activity))) },
            filters, mockk { every { observeTransactionsByMemo(any()) } returns flowOf(MemoMatches(emptySet())) },
            mockk(), mockk { every { contacts } returns flowOf(emptyList()) },
            RuntimeEnvironment.getApplication(), preferences(hidden),
        ).observe().produceIn(backgroundScope)
        val empty = results.receive()
        assertEquals(emptyList<ActivityData>(), empty.rows)
        assertTrue(empty.searchRestricted)
        hidden.value = false
        assertEquals(listOf(activity), results.receive().rows)
        hidden.value = true
        assertEquals(emptyList<ActivityData>(), results.receive().rows)
        filters.applyFulltext("BTC")
        assertEquals(listOf(activity), results.receive().rows)
        filters.applyFulltext("1.23456789")
        assertEquals(emptyList<ActivityData>(), results.receive().rows)
        filters.applyFulltext("swapped")
        assertEquals(listOf(activity), results.receive().rows)
        filters.applyFulltext("unmatched-query")
        assertTrue(results.receive().searchRestricted)
        hidden.value = false
        val visible = results.receive()
        assertEquals(emptyList<ActivityData>(), visible.rows)
        assertEquals(false, visible.searchRestricted)
        filters.applyFulltext("1.23456789")
        assertEquals(listOf(activity), results.receive().rows)
    }

    private fun preferences(hidden: MutableStateFlow<Boolean> = MutableStateFlow(false)): StandardPreferenceProvider {
        val key = co.electriccoin.zcash.ui.preference.StandardPreferenceKeys.IS_HIDE_BALANCES.key
        val provider = mockk<PreferenceProvider> {
            every { observe(key) } returns hidden.map { it.toString() }
            coEvery { getString(key) } answers { hidden.value.toString() }
        }
        return mockk<StandardPreferenceProvider> { coEvery { this@mockk.invoke() } returns provider }
    }

    @Test
    fun hiddenAmountsStillMatchDisplayedCurrencyAndPartialTickers() = runTest {
        val ordinary = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { rejection } returns null
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32))
                every { recipient } returns null
                every { memoCount } returns 0
                every { overview } returns mockk { every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED }
            },
            TransactionMetadata(false, true, null, null),
        )
        assertEquals(listOf(ordinary), filteredActivities("zec", ordinary, hidden = true))
        assertTrue(filteredActivities("0.01", ordinary, hidden = true).isEmpty())
        every { activity.swap.destination.tokenTicker } returns "USDC"
        assertEquals(listOf(activity), filteredActivities("usd", hidden = true))
        every { activity.swap.status } returns SwapStatus.REFUNDED
        every { activity.swap.origin.tokenTicker } returns "WBTC"
        assertEquals(listOf(activity), filteredActivities("wbt", hidden = true))
        assertTrue(filteredActivities("usd", hidden = true).isEmpty())
    }

    @Test
    fun findReportedSwapTransactionsByFullIdOnlyWithBalancesVisible() = runTest {
        val deposit = "ab".repeat(32)
        val payout = "Ab".repeat(44)
        val report = mockk<co.electriccoin.zcash.ui.common.model.SwapQuoteStatus> {
            every { originAsset.chainTicker } returns "btc"
            every { destinationAsset.chainTicker } returns "sol"
            every { originTransactionIds } returns
                List(16) { deposit } + listOf("https://example.org/$deposit", "cd".repeat(32))
            every { destinationTransactionIds } returns listOf(payout)
        }
        assertTrue(filteredActivities(deposit).isEmpty())
        val hashes = report.reportedTransactionHashes()
        assertEquals(3, hashes.size)
        every { activity.swap.reportedIdHashes } returns hashes
        assertEquals(listOf(activity), filteredActivities(" ${deposit.uppercase()} "))
        assertEquals(listOf(activity), filteredActivities("cd".repeat(32)))
        assertEquals(listOf(activity), filteredActivities(payout))
        assertTrue(filteredActivities(payout.lowercase()).isEmpty())
        assertTrue(filteredActivities(deposit.take(32)).isEmpty())
        assertTrue(filteredActivities(deposit, hidden = true).isEmpty())
    }

    private suspend fun filteredActivities(
        query: String,
        row: ActivityData = activity,
        hidden: Boolean = false,
    ): List<ActivityData> {
        val getActivities =
            mockk<GetActivitiesUseCase> {
                every { observe() } returns flowOf(ActivityResults(listOf(row)))
            }
        val transactionRepository =
            mockk<TransactionRepository> {
                every { observeTransactionsByMemo(any()) } returns flowOf(MemoMatches(emptySet()))
            }
        val restoreTimestamp =
            mockk<RestoreTimestampDataSource> {
                coEvery { getOrCreate() } returns Instant.EPOCH
            }
        val filters = TransactionFilterRepositoryImpl().apply { applyFulltext(query) }
        return GetFilteredActivitiesUseCase(
            getActivities = getActivities,
            transactionFilterRepository = filters,
            transactionRepository = transactionRepository,
            restoreTimestampDataSource = restoreTimestamp,
            addressBookRepository = mockk { every { contacts } returns flowOf(emptyList()) },
            context = RuntimeEnvironment.getApplication(),
            preferences = preferences(MutableStateFlow(hidden)),
        ).observeRows().filterNotNull().first()
    }
}
