package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TransactionRepositoryAccountTest {
    @Test
    fun requiresExplicitAccountAndSameSyncedTipAcrossRead() = runTest {
        val requested = AccountUuid.new(ByteArray(16) { it.toByte() })
        val tip = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
        val scanned = MutableStateFlow<BlockHeight?>(BlockHeight.new(99))
        val engine = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns scanned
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
        assertEquals(emptyList(), repository.getTaxTransactions(requested))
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
