package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.TransactionState
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionRepositoryAccountTest {
    @Test
    fun approvedAccountRemainsTheQuerySourceWhenSelectionChanges() = runTest {
        assertApprovedAccountSnapshot(listOf(transaction(1)))
    }

    @Test
    fun emptyApprovedAccountRemainsEmptyWhenAnotherAccountHasTransactions() = runTest {
        assertApprovedAccountSnapshot(emptyList())
    }

    @Test
    fun selectedHistorySharesTheSdkQueryAndOnlyReportsLoadedRowsForTheirOwner() = runTest {
        val first = EditAccountFixtures.zodl()
        val second = EditAccountFixtures.keystone()
        val firstId = first.sdkAccount.accountUuid
        val secondId = second.sdkAccount.accountUuid
        val selected = MutableStateFlow<WalletAccount?>(first)
        val firstRows = MutableSharedFlow<List<TransactionOverview>>(replay = 1)
        val secondRows = MutableSharedFlow<List<TransactionOverview>>(replay = 1)
        val sdk = mockk<Synchronizer> {
            coEvery { getTransactions(firstId) } returns firstRows
            coEvery { getTransactions(secondId) } returns secondRows
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            coEvery { getTransactionOutputs() } returns emptyMap()
            coEvery { getRecipients() } returns emptyMap()
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(sdk)
        }
        val repository = TransactionRepositoryImpl(accounts, provider, scope = backgroundScope)
        val home = MutableStateFlow<List<Transaction>?>(null)
        val firstHistory = MutableStateFlow<List<Transaction>?>(null)
        val secondHistory = MutableStateFlow<List<Transaction>?>(null)
        backgroundScope.launch { repository.transactions.collect { home.value = it } }
        backgroundScope.launch { repository.observeSelectedTransactions(firstId).collect { firstHistory.value = it } }
        backgroundScope.launch { repository.observeSelectedTransactions(secondId).collect { secondHistory.value = it } }
        val row = transaction(3)
        firstRows.emit(listOf(row))
        runCurrent()
        assertEquals(listOf(row.txId), firstHistory.value?.map { it.id })
        assertEquals(firstHistory.value, home.value)
        assertNull(secondHistory.value)
        coVerify(exactly = 1) { sdk.getTransactions(firstId) }

        selected.value = second
        runCurrent()
        assertNull(firstHistory.value)
        assertNull(secondHistory.value)
        assertNull(home.value)
        secondRows.emit(emptyList())
        runCurrent()
        assertEquals(emptyList(), secondHistory.value)
        assertEquals(secondHistory.value, home.value)
        assertNull(firstHistory.value)
        coVerify(exactly = 1) { sdk.getTransactions(secondId) }
    }

    private suspend fun TestScope.assertApprovedAccountSnapshot(approvedRows: List<TransactionOverview>) {
        val approved = EditAccountFixtures.zodl()
        val other = EditAccountFixtures.keystone()
        val approvedUuid = approved.sdkAccount.accountUuid
        val otherUuid = other.sdkAccount.accountUuid
        val selected = MutableStateFlow<WalletAccount?>(approved)
        val approvedTransactions = MutableSharedFlow<List<TransactionOverview>>(replay = 1)
        val sdk = mockk<Synchronizer> {
            coEvery { getTransactions(approvedUuid) } returns approvedTransactions
            coEvery { getTransactions(otherUuid) } returns flowOf(listOf(transaction(2)))
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            coEvery { getTransactionOutputs() } returns emptyMap()
            coEvery { getRecipients() } returns emptyMap()
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(sdk)
        }
        val repository = TransactionRepositoryImpl(accounts, provider)
        val pendingExport = async { repository.getTransactions(approvedUuid) }
        runCurrent()
        coVerify(exactly = 1) { sdk.getTransactions(approvedUuid) }

        selected.value = other
        runCurrent()
        assertFalse(pendingExport.isCompleted)
        selected.value = approved
        runCurrent()
        approvedTransactions.emit(approvedRows)

        val snapshot = pendingExport.await()
        assertEquals(approvedRows.map { it.txId }, snapshot.map { it.id })
        assertEquals(approvedRows.map { approvedUuid }, snapshot.map { it.accountUuid })
        coVerify(exactly = 1) { sdk.getTransactions(approvedUuid) }
        coVerify(exactly = 0) { sdk.getTransactions(otherUuid) }
    }

    private fun transaction(marker: Byte) =
        TransactionOverview(
            txId = TransactionId.new(ByteArray(32) { marker }),
            minedHeight = null,
            expiryHeight = null,
            index = null,
            raw = null,
            isSentTransaction = false,
            netValue = Zatoshi(1),
            totalSpent = Zatoshi(0),
            totalReceived = Zatoshi(1),
            feePaid = null,
            isChange = false,
            receivedNoteCount = 1,
            sentNoteCount = 0,
            memoCount = 0,
            blockTimeEpochSeconds = null,
            transactionState = TransactionState.Pending,
            isShielding = false,
            spentNoteCount = 0,
            poolCrossingValue = null,
            isTrusted = false,
            zip318Kind = Zip318Kind.NOT_CLASSIFIED,
        )
}
