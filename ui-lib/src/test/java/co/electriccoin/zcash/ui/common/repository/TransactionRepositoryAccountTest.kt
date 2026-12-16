package co.electriccoin.zcash.ui.common.repository

import android.content.Context
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.SubmitRejection
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.TransactionState
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.di.repositoryModule
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun exportRefusesCatchUpAndAllowsAnEmptyYearAfterTheCurrentScanCatchesUp() = runTest {
        val fixture = HistoryReadinessFixture()
        val accountUuid = fixture.account.sdkAccount.accountUuid
        fixture.scanned.value = BlockHeight.new(90)
        fixture.status.value = Synchronizer.Status.SYNCING
        assertFailsWith<TransactionHistoryNotSyncedException> { fixture.repository.getTransactions(accountUuid) }
        fixture.status.value = Synchronizer.Status.SYNCED
        assertFailsWith<TransactionHistoryNotSyncedException> { fixture.repository.getTransactions(accountUuid) }
        coVerify(exactly = 0) { fixture.engine.getTransactions(accountUuid) }

        fixture.scanned.value = fixture.tip.value
        fixture.rows.emit(emptyList())
        assertEquals(emptyList(), fixture.repository.getTransactions(accountUuid))
        coVerify(exactly = 1) { fixture.engine.getTransactions(accountUuid) }
    }

    @Test
    fun replacementEngineCannotSupplyRowsForTheOriginalExport() = runTest {
        val fixture = HistoryReadinessFixture()
        val accountUuid = fixture.account.sdkAccount.accountUuid
        val export = async { assertFailsWith<TransactionHistoryNotSyncedException> {
            fixture.repository.getTransactions(accountUuid)
        } }
        runCurrent()
        coVerify(exactly = 1) { fixture.engine.getTransactions(accountUuid) }
        val replacement = mockk<Synchronizer>()
        fixture.current.value = replacement
        export.await()
        coVerify(exactly = 0) { replacement.getTransactions(accountUuid) }
    }

    @Test
    fun retiredEngineCannotSupplyHistoryWhileItsReplacementIsStillStarting() = runTest {
        val fixture = HistoryReadinessFixture()
        val accountUuid = fixture.account.sdkAccount.accountUuid
        val graph = fixture.repositoryGraph()
        try {
            val repository = graph.koin.get<TransactionRepository>()
            val export = async { assertFailsWith<TransactionHistoryNotSyncedException> {
                repository.getTransactions(accountUuid)
            } }
            runCurrent()
            coVerify(exactly = 1) { fixture.engine.getTransactions(accountUuid) }
            fixture.transport.retire(fixture.engine)
            fixture.rows.emit(emptyList())
            export.await()
            assertEquals(fixture.engine, fixture.current.value)
            assertFailsWith<TransactionHistoryNotSyncedException> { repository.getTransactions(accountUuid) }
            coVerify(exactly = 1) { fixture.engine.getTransactions(accountUuid) }
        } finally {
            graph.close()
        }
    }

    @Test
    fun caughtUpNewTipDuringEnrichmentCannotApproveTheOlderRows() = runTest {
        val fixture = HistoryReadinessFixture()
        val enriching = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { fixture.engine.getTransactionOutputs() } coAnswers {
            enriching.complete(Unit)
            release.await()
            emptyMap()
        }
        coEvery { fixture.engine.getRecipients() } returns emptyMap()
        fixture.rows.emit(listOf(transaction(1)))
        val export = async { assertFailsWith<TransactionHistoryNotSyncedException> {
            fixture.repository.getTransactions(fixture.account.sdkAccount.accountUuid)
        } }
        enriching.await()
        fixture.tip.value = BlockHeight.new(101)
        fixture.scanned.value = fixture.tip.value
        release.complete(Unit)
        export.await()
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
            every { rejectedTransactions } returns flowOf(emptyMap())
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            coEvery { getTransactionOutputs() } returns emptyMap()
            coEvery { getRecipients() } returns emptyMap()
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(sdk)
        }
        val repository = TransactionRepositoryImpl(accounts, provider, scope = backgroundScope,
            transportAccess = WalletTransportAccess())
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
            every { rejectedTransactions } returns flowOf(emptyMap())
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { networkHeight } returns MutableStateFlow(BlockHeight.new(100))
            every { fullyScannedHeight } returns MutableStateFlow(BlockHeight.new(100))
            coEvery { getTransactionOutputs() } returns emptyMap()
            coEvery { getRecipients() } returns emptyMap()
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(sdk)
            every { isCurrentEngine(sdk) } returns true
        }
        val repository = TransactionRepositoryImpl(accounts, provider, transportAccess = WalletTransportAccess())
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

    private class HistoryReadinessFixture {
        val account = EditAccountFixtures.zodl()
        val rows = MutableSharedFlow<List<TransactionOverview>>(replay = 1)
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val tip = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
        val scanned = MutableStateFlow(tip.value)
        val engine = mockk<Synchronizer> {
            every { rejectedTransactions } returns flowOf(emptyMap())
            every { status } returns this@HistoryReadinessFixture.status
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns scanned
            coEvery { getTransactions(account.sdkAccount.accountUuid) } returns rows
        }
        val current = MutableStateFlow<Synchronizer?>(engine)
        private val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns current
            every { isCurrentEngine(any()) } answers { firstArg<Synchronizer>() === current.value }
        }
        private val accounts = mockk<AccountDataSource> {
            every { selectedAccount } returns MutableStateFlow<WalletAccount?>(account)
        }
        val transport = WalletTransportAccess()
        val repository = TransactionRepositoryImpl(accounts, provider, transportAccess = transport)

        fun repositoryGraph() = koinApplication {
            modules(repositoryModule, module {
                single<AccountDataSource> { accounts }
                single<SynchronizerProvider> { provider }
                single<WalletTransportAccess> { transport }
                single<Context> { mockk(relaxed = true) }
                single<MetadataRepository> { mockk(relaxed = true) }
            })
        }
    }

    @Test
    fun onlyUnminedOutgoingRowsFollowTheCurrentSdkRejection() {
        val incoming = transaction(1)
        val sent = incoming.copy(isSentTransaction = true)
        val shield = incoming.copy(isShielding = true)
        val refusal = SubmitRejection.INVALID
        assertEquals(null, incoming.activeRejection(refusal))
        assertEquals(refusal, sent.activeRejection(refusal))
        assertEquals(refusal, shield.activeRejection(refusal))
        assertEquals(null, sent.activeRejection(null))
        assertEquals(null, sent.copy(minedHeight = BlockHeight.new(100)).activeRejection(refusal))
        assertEquals(null, sent.copy(transactionState = TransactionState.Expired).activeRejection(refusal))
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
