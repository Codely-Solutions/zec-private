package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.verify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GetFilteredActivitiesUseCaseTest {
    private val activity =
        ActivityData.BySwap(
            mockk<TransactionSwapMetadata> {
                every { lastUpdated } returns Instant.EPOCH
                every { depositAddress } returns "synthetic-deposit"
                every { amountOutFormatted } returns BigDecimal("1.23456789")
                every { totalFeesUsd } returns BigDecimal.ZERO
            }
        )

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
    fun stalledContactsCannotHideKnownMatchesOrBlockUnrelatedFilters() = runTest {
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { timestamp } returns Instant.EPOCH
                every { id } returns TransactionId.new(ByteArray(32))
                every { recipient } returns "recipient"
            },
            TransactionMetadata(true, false, "note", null)
        )
        val filters = TransactionFilterRepositoryImpl()
        val id = row.transaction.id
        val repo = mockk<TransactionRepository> {
            every { observeTransactionsByMemo(any()) } returns flowOf(emptyList())
            every { observeTransactionsByMemo("memo") } returns flowOf(listOf(id))
        }
        val useCase = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(listOf(row)) },
            filters, repo, mockk(), mockk { every { contacts } returns flowOf(null) },
            RuntimeEnvironment.getApplication()
        )
        for (text in listOf("recipient", "memo", "note")) {
            filters.applyFulltext(text)
            assertEquals(listOf(row), useCase.observe().first())
        }
        filters.apply(listOf(TransactionFilter.RECEIVED))
        assertEquals(emptyList<ActivityData>(), useCase.observe().first())
    }

    @Test
    fun largeHistoryUsesOneRestoreReadAndOnlySearchesContactsOnDemand() = runTest {
        val row = ActivityData.ByTransaction(
            mockk<SendTransaction.Success> {
                every { timestamp } returns Instant.EPOCH
                every { memoCount } returns 1
                every { amount } returns Zatoshi(1000)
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
            every { observeTransactionsByMemo("ali") } returns flowOf(emptyList())
        }
        val useCase = GetFilteredActivitiesUseCase(
            mockk { every { observe() } returns flowOf(rows + activity) },
            filters, transactions, restored, contacts, RuntimeEnvironment.getApplication()
        )
        filters.applyFulltext("al")
        assertEquals(rows + activity, useCase.observe().filterNotNull().first())
        coVerify(exactly = 0) { restored.getOrCreate() }
        verify(exactly = 0) { contacts.contacts }
        filters.apply(listOf(TransactionFilter.SENT, TransactionFilter.RECEIVED, TransactionFilter.UNREAD))
        filters.applyFulltext(" ali ")
        val results = useCase.observe().produceIn(backgroundScope)
        assertEquals(null, results.receive())
        book.value = listOf(
            mockk {
                every { name } returns "Alice"
                every { address } returns "recipient"
            }
        )
        assertEquals(rows, results.receive())
        coVerify(exactly = 1) { restored.getOrCreate() }
        verify(exactly = 1) { contacts.contacts }
    }

    private suspend fun filteredActivities(query: String): List<ActivityData> {
        val getActivities =
            mockk<GetActivitiesUseCase> {
                every { observe() } returns flowOf(listOf(activity))
            }
        val transactionRepository =
            mockk<TransactionRepository> {
                every { observeTransactionsByMemo(any()) } returns flowOf(emptyList())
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
        ).observe().filterNotNull().first()
    }
}
