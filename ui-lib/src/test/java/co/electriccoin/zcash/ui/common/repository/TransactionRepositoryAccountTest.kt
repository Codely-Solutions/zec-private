package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TransactionRepositoryAccountTest {
    @Test
    fun interruptedSearchDoesNotBlockTheNextWalletOrRetryThePreviousOne() = runTest {
        val old = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flow {
                throw kotlinx.coroutines.CancellationException("interrupted")
            }
        }
        val current = MutableStateFlow<Synchronizer?>(old)
        val repository = TransactionRepositoryImpl(
            mockk { every { selectedAccount } returns flowOf(null) },
            mockk { every { synchronizer } returns current },
        )
        val results = repository.observeTransactionsByMemo("memo").produceIn(backgroundScope)
        assertEquals(MemoMatches(), results.receive())
        val oldRetry = checkNotNull(results.receive().retry)
        val hits = listOf(TransactionId.new(ByteArray(32)))
        current.value = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flowOf(hits)
        }
        assertEquals(MemoMatches(), results.receive())
        assertEquals(MemoMatches(hits.toSet()), results.receive())
        oldRetry()
        coVerify(exactly = 1) { old.getTransactionsByMemoSubstring("memo") }
    }

    @Test
    fun directReplacementClearsMemoHitsBeforeNewSearchCompletes() = runTest {
        val hits = listOf(TransactionId.new(ByteArray(32)))
        val current = MutableStateFlow<Synchronizer?>(mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flowOf(hits)
        })
        val repository = TransactionRepositoryImpl(
            mockk { every { selectedAccount } returns flowOf(null) },
            mockk { every { synchronizer } returns current },
        )
        val results = repository.observeTransactionsByMemo("memo").produceIn(backgroundScope)
        assertEquals(MemoMatches(), results.receive())
        assertEquals(MemoMatches(hits.toSet()), results.receive())
        current.value = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flowOf(emptyList())
        }
        assertEquals(MemoMatches(), results.receive())
        assertEquals(MemoMatches(emptySet()), results.receive())
    }

    @Test
    fun replacingTheSynchronizerCancelsTheOldMemoLookupAndSearchesTheNewWallet() = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val old = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flow {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        val current = MutableStateFlow<Synchronizer?>(old)
        val repository = TransactionRepositoryImpl(
            mockk { every { selectedAccount } returns flowOf(null) },
            mockk { every { synchronizer } returns current },
        )
        val results = repository.observeTransactionsByMemo("memo").produceIn(backgroundScope)
        started.await()
        current.value = null
        stopped.await()
        assertEquals(MemoMatches(), results.receive())
        current.value = mockk<Synchronizer> {
            coEvery { getTransactionsByMemoSubstring("memo") } returns flowOf(emptyList())
        }
        assertEquals(0, results.receive().ids?.size)
    }

    @Test
    fun requiresExplicitAccountAndSameSyncedTipAcrossRead() = runTest {
        val requested = AccountUuid.new(ByteArray(16) { it.toByte() })
        val tip = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
        val scanned = MutableStateFlow<BlockHeight?>(BlockHeight.new(99))
        val fresh = MutableStateFlow(true)
        val engine = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns scanned
            every { isChainTipFresh } returns fresh
            every { rejectedTransactions } returns MutableStateFlow(emptyMap())
            coEvery { getTransactions(requested) } returns flowOf(emptyList())
        }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(engine)
            every { isCurrentSynchronizer(engine) } returns true
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns flowOf(null) }
        val repository = TransactionRepositoryImpl(accounts, provider)
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
        coVerify(exactly = 0) { engine.getTransactions(any()) }
        scanned.value = tip.value
        fresh.value = false
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
        coVerify(exactly = 0) { engine.getTransactions(any()) }
        fresh.value = true
        assertEquals(emptyList(), repository.getTaxTransactions(requested))
        coEvery { engine.getTransactions(requested) } returns flow {
            fresh.value = false
            emit(emptyList())
        }
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
        fresh.value = true
        coEvery { engine.getTransactions(requested) } returns flow {
            tip.value = BlockHeight.new(101)
            scanned.value = tip.value
            emit(emptyList())
        }
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
        every { engine.status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
        every { engine.status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
        every { provider.isCurrentSynchronizer(engine) } returns false
        assertFailsWith<IllegalStateException> { repository.getTaxTransactions(requested) }
    }
}
