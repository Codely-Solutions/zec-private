package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GetFilteredActivitiesUseCaseTest {
    private val activity =
        ActivityData.BySwap(
            mockk<TransactionSwapMetadata> {
                every { lastUpdated } returns Instant.EPOCH
                every { depositAddress } returns "synthetic-deposit"
                every { destination } returns SwapAssetTestFixture.zecSimpleAsset()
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
    fun historyAndAddressSearchWorkWhileContactNamesAreUnavailable() = runTest(timeout = 5.seconds) {
        val recipient = "synthetic-recipient"
        val sent = ActivityData.ByTransaction(
            mockk<SendTransaction> {
                every { timestamp } returns Instant.EPOCH
                every { this@mockk.recipient } returns recipient
                every { amount } returns Zatoshi(10)
                every { id } returns mockk()
            },
            TransactionMetadata(isBookmarked = false, isRead = true, note = null, swapMetadata = null),
        )
        val contact = EnhancedABContact(
            AddressBookContact("Alice", recipient, kotlin.time.Instant.fromEpochMilliseconds(0), chain = null),
            blockchain = null,
        )
        val book = MutableStateFlow<List<EnhancedABContact>?>(null)
        val bookReads = AtomicInteger()
        val addressBook = mockk<AddressBookRepository> {
            every { contacts } returns flow {
                bookReads.incrementAndGet()
                emitAll(book)
            }
            every { observeContactByAddress(recipient) } returns book.filterNotNull().map { it.firstOrNull() }
        }
        val getActivities = mockk<GetActivitiesUseCase> { every { observe() } returns flowOf(listOf(sent)) }
        val transactions = mockk<TransactionRepository> {
            every { observeTransactionsByMemo(any()) } returns flowOf(emptyList())
        }
        val filters = TransactionFilterRepositoryImpl()
        val reads = GetFilteredActivitiesUseCase(
            getActivities,
            filters,
            transactions,
            mockk(),
            addressBook,
            RuntimeEnvironment.getApplication(),
        ).observe().filterNotNull().produceIn(backgroundScope)

        assertEquals(listOf(sent), reads.receive().activities)
        assertEquals(0, bookReads.get())
        verify(exactly = 0) { addressBook.observeContactByAddress(any()) }

        filters.applyFulltext("Alice")
        assertTrue(reads.receive().activities.isEmpty())
        book.value = listOf(contact)
        assertEquals(listOf(sent), reads.receive().activities)
        book.value = null
        assertTrue(reads.receive().activities.isEmpty())

        filters.applyFulltext("recipient")
        assertEquals(listOf(sent), reads.receive().activities)
        reads.cancel()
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
        val restoreTimestamp = mockk<RestoreTimestampDataSource>()
        val filters = TransactionFilterRepositoryImpl().apply { applyFulltext(query) }
        val result = GetFilteredActivitiesUseCase(
            getActivities = getActivities,
            transactionFilterRepository = filters,
            transactionRepository = transactionRepository,
            restoreTimestampDataSource = restoreTimestamp,
            addressBookRepository = mockk { every { contacts } returns flowOf(emptyList()) },
            context = RuntimeEnvironment.getApplication(),
        ).observe().filterNotNull().first()
        coVerify(exactly = 0) { restoreTimestamp.getOrCreate() }
        return result.activities
    }
}
