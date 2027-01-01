package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.datasource.SwapReportReferences
import co.electriccoin.zcash.ui.common.model.SwapQuote
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSource
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [MetadataRepositoryImpl] passing the data source's save result up to its callers instead of
 * swallowing a failed edit.
 */
class MetadataRepositoryUpdateTest {
    private val ownerUuid = AccountUuid.new(ByteArray(16) { 1 })
    private val owner = mockk<WalletAccount>(relaxed = true) {
        every { sdkAccount.accountUuid } returns ownerUuid
    }
    private val otherUuid = AccountUuid.new(ByteArray(16) { 2 })
    private val otherOwner = mockk<WalletAccount>(relaxed = true) {
        every { sdkAccount.accountUuid } returns otherUuid
    }
    private val selected = MutableStateFlow<WalletAccount?>(owner)
    private val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(owner, otherOwner))
    private val access = WalletWriteAccess()
    private val key = mockk<MetadataKey>()
    private val otherKey = mockk<MetadataKey>()
    private val metadataDataSource = mockk<MetadataDataSource>()
    private val source = mockk<AccountDataSource> {
        every { selectedAccount } returns selected
        every { allAccounts } returns accounts
        coEvery { getSelectedAccount() } answers { checkNotNull(selected.value) }
    }
    private val repository =
        MetadataRepositoryImpl(
            accountDataSource = source,
            metadataDataSource = metadataDataSource,
            metadataKeyStorageProvider =
                mockk<MetadataKeyStorageProvider>().also { provider ->
                    coEvery { provider.get(ownerUuid) } returns key
                    coEvery { provider.get(otherUuid) } returns otherKey
                },
            persistableWalletProvider = mockk(),
            simpleSwapAssetProvider = mockk(relaxed = true),
            walletWriteAccess = access,
        )

    @Test
    fun staleSelectionCannotStartASwapLookup() = runTest {
        val swaps = mockk<SwapRepository>()
        coEvery { source.confirmSelection(owner) } returns null
        val lookup = co.electriccoin.zcash.ui.common.usecase.GetSwapStatusUseCase(repository, swaps)
        val result = lookup("deposit")
        assertTrue(result.error != null && result.savedMetadata == null)
        coVerify(exactly = 1) { source.confirmSelection(owner) }
        coVerify(exactly = 0) { swaps.checkSwapStatus(any()) }
    }

    @Test
    fun delayedTransactionActionsStayWithTheOriginalAccountAndExpireOnReset() = runTest {
        val original = TransactionNoteOwner(ownerUuid, access.token())
        selected.value = otherOwner
        coEvery { metadataDataSource.setTxBookmarked("tx1", key, true) } returns true
        coEvery { metadataDataSource.markTxMemoAsRead("tx1", key) } returns true
        assertTrue(repository.setTxBookmark("tx1", original, true))
        assertTrue(repository.markTxMemoAsRead("tx1", original))
        access.beginReset()
        assertFalse(repository.setTxBookmark("tx1", original, true))
        assertFalse(repository.markTxMemoAsRead("tx1", original))
        coVerify(exactly = 1) { metadataDataSource.setTxBookmarked("tx1", any(), true) }
        coVerify(exactly = 1) { metadataDataSource.markTxMemoAsRead("tx1", any()) }
    }

    @Test
    fun aSavedEditReportsTrue() =
        runTest {
            coEvery { metadataDataSource.setTxBookmarked("tx1", key, true) } returns true
            coEvery { metadataDataSource.replaceTxNote("tx1", key, null, "note") } returns true
            coEvery { metadataDataSource.replaceTxNote("tx1", key, null, null) } returns true

            assertTrue(repository.setTxBookmark("tx1", TransactionNoteOwner(ownerUuid, access.token()), true))
            assertTrue(repository.createOrUpdateTxNote("tx1", "note", ownerUuid, access.token(), null))
            assertTrue(repository.deleteTxNote("tx1", ownerUuid, access.token(), null))
        }

    @Test
    fun anUnsavedEditReportsFalse() =
        runTest {
            coEvery { metadataDataSource.setTxBookmarked("tx1", key, true) } returns false
            coEvery { metadataDataSource.replaceTxNote("tx1", key, null, "note") } returns false
            coEvery { metadataDataSource.replaceTxNote("tx1", key, null, null) } returns false
            assertFalse(repository.setTxBookmark("tx1", TransactionNoteOwner(ownerUuid, access.token()), true))
            assertFalse(repository.createOrUpdateTxNote("tx1", "note", ownerUuid, access.token(), null))
            assertFalse(repository.deleteTxNote("tx1", ownerUuid, access.token(), null))
        }

    @Test
    fun aThrowingEditReportsFalse() =
        runTest {
            coEvery { metadataDataSource.replaceTxNote("tx1", key, null, "note") } throws IOException()

            assertFalse(repository.createOrUpdateTxNote("tx1", "note", ownerUuid, access.token(), null))
        }

    @Test
    fun notesUseTheirDisplayedAccountAndRejectAnExpiredWallet() = runTest {
        coEvery { metadataDataSource.readTxNote("tx1", key) } returns "stored"
        coEvery { metadataDataSource.readTxNote("tx1", otherKey) } returns "other wallet"
        coEvery { metadataDataSource.replaceTxNote("tx1", key, null, "note") } returns true
        val token = access.token()
        selected.value = otherOwner
        assertEquals("stored", repository.readTxNote("tx1", ownerUuid, token))
        assertEquals("other wallet", repository.readTxNote("tx1", otherUuid, token))
        assertTrue(repository.createOrUpdateTxNote("tx1", "note", ownerUuid, token, null))
        coVerify(exactly = 0) { metadataDataSource.replaceTxNote("tx1", otherKey, null, "note") }

        val absent = AccountUuid.new(ByteArray(16) { 3 })
        assertFalse(repository.createOrUpdateTxNote("tx1", "note", absent, token, null))
        access.beginReset()
        assertFalse(repository.createOrUpdateTxNote("tx1", "note", ownerUuid, token, null))
        assertFailsWith<TransactionNoteSessionExpiredException> { repository.readTxNote("tx1", ownerUuid, token) }
        coVerify(exactly = 1) { metadataDataSource.readTxNote("tx1", key) }
        coVerify(exactly = 1) { metadataDataSource.replaceTxNote("tx1", key, null, "note") }
    }

    @Test
    fun notesCanRetryOnceTheirAccountLoadsInTheSameWalletSession() = runTest {
        coEvery { metadataDataSource.readTxNote("tx1", key) } returns "stored"
        val token = access.token()
        accounts.value = null
        val failure = assertFailsWith<IllegalStateException> { repository.readTxNote("tx1", ownerUuid, token) }
        assertFalse(failure is TransactionNoteSessionExpiredException)

        accounts.value = listOf(owner)
        assertEquals("stored", repository.readTxNote("tx1", ownerUuid, token))
    }

    @Test
    fun incomingFundingUsesTheOriginalKeyAndRejectsAnExpiredOwner() = runTest {
        val quote = mockk<SwapQuote>(relaxed = true) {
            every { mode } returns SwapMode.FLEX_INPUT
            every { amountOutFormatted } returns BigDecimal.ONE
            every { minimumAmountOut } returns BigDecimal("0.97")
            every { deadline } returns kotlin.time.Instant.fromEpochMilliseconds(123456789L)
            every { minimumAmountIn } returns BigDecimal("0.91")
            every { refundAddress.address } returns "refund-address"
            every { originAsset.assetId } returns "test:coin"
            every { destinationAsset.assetId } returns "test:zec"
            every { destinationAddress.address } returns "receiver"
        }
        var current = true
        val expected = SwapQuoteData.Success(quote, IncomingOwner(owner) { current })
        selected.value = otherOwner
        coEvery { metadataDataSource.reserveSwap(any(), key) } returns true
        assertTrue(repository.trackIncoming(expected))
        current = false
        assertFalse(repository.trackIncoming(expected))
        coVerify(exactly = 1) {
            metadataDataSource.reserveSwap(withArg { record ->
                assertEquals(paymentRecipientHash("receiver"), record.approvedRecipientHash)
                assertEquals("test:coin", record.approvedOrigin?.providerId)
                assertEquals("test:zec", record.approvedDestination?.providerId)
                assertEquals(BigDecimal("0.97"), record.approvedOutput)
                assertEquals(123456789L, record.originalDepositDeadlineMillis)
                assertEquals(BigDecimal("0.91"), record.originalMinimumDeposit)
                assertEquals(paymentRecipientHash("refund-address"), record.approvedRefundHash)
                assertEquals(null, record.fundingReservation)
            }, key)
        }
    }

    @Test
    fun rejectedExpiryIsNotPublishedOverASavedSettlement() = runTest {
        val saved = mockk<TransactionSwapMetadata> { every { depositAddress } returns "deposit" }
        val tracked = TrackedSwap(saved, owner, access.token()) { true }
        val remote = mockk<SwapQuoteStatus>(relaxed = true) {
            every { statusUpdatedAt } returns null
            every { originTransactionIds } returns emptyList()
            every { destinationTransactionIds } returns emptyList()
            every { status } returns SwapStatus.EXPIRED
            every { mode } returns SwapMode.EXACT_INPUT
            every { amountOutFormatted } returns BigDecimal.ZERO
            every { refundedFormatted } returns null
        }
        coEvery {
            metadataDataSource.updateSwap(
                "deposit", any(), any(), any(), any(), any(), key, null, false, null, SwapReportReferences(), any()
            )
        } returns false
        assertFailsWith<IllegalStateException> { repository.updateSwap(tracked, remote) }
        every { remote.status } returns SwapStatus.REFUNDED
        assertFailsWith<IllegalStateException> { repository.updateSwap(tracked, remote) }
    }

    @Test
    fun committedRefundReachesOnlyCurrentObserversEvenWhenItsWriterLeaves() = runTest {
        val saved = mockk<TransactionSwapMetadata> { every { depositAddress } returns "deposit" }
        val version = access.token()
        val tracked = TrackedSwap(saved, owner, version) { access.permits(version) }
        val remote = mockk<SwapQuoteStatus>(relaxed = true) {
            every { statusUpdatedAt } returns null
            every { status } returns SwapStatus.REFUNDED
            every { mode } returns SwapMode.FLEX_INPUT
            every { amountOutFormatted } returns BigDecimal.ZERO
            every { refundedFormatted } returns BigDecimal.TEN
        }
        val depositId = "12".repeat(32)
        every { remote.originAsset.chainTicker } returns "btc"
        every { remote.originTransactionIds } returns listOf(depositId)
        every { remote.destinationTransactionIds } returns emptyList()
        every { remote.refundAddress } returns co.electriccoin.zcash.ui.common.model.DynamicSwapAddress("refund")
        val expectedIds = SwapReportReferences(listOf(swapTransactionHash(depositId)), paymentRecipientHash("refund"))
        val delivered = mutableListOf<SwapQuoteStatus>()
        val feed = tracked.settlements
        fun watch(account: WalletAccount, version: Long) =
            feed.listen(TrackedSwap(saved, account, version, settlements = feed) { true }) { report, _ ->
                delivered.add(report)
            }
        val detach = watch(owner, access.token())
        val unrelated = mockk<TransactionSwapMetadata> { every { depositAddress } returns "different" }
        feed.listen(TrackedSwap(unrelated, owner, access.token()) { true }) { report, _ -> delivered.add(report) }
        feed.listen(TrackedSwap(saved, owner, access.token()) { false }) { report, _ -> delivered.add(report) }
        watch(otherOwner, access.token())
        watch(owner, access.token() + 1)
        selected.value = otherOwner
        val stored = CompletableDeferred<Unit>()
        val resumeCaller = CompletableDeferred<Unit>()
        val onSaved = io.mockk.slot<(BigDecimal?) -> Unit>()
        coEvery {
            metadataDataSource.updateSwap(
                "deposit", any(), any(), any(), any(), any(), key, BigDecimal.TEN, false, null,
                expectedIds, capture(onSaved)
            )
        } coAnswers {
            stored.complete(Unit)
            resumeCaller.await()
            onSaved.captured(BigDecimal.TEN)
            true
        }
        val writer = launch { repository.updateSwap(tracked, remote) }
        stored.await()
        writer.cancel()
        resumeCaller.complete(Unit)
        writer.join()
        assertTrue(writer.isCancelled)
        assertEquals(listOf(remote), delivered)
        every { remote.status } returns SwapStatus.FAILED
        repository.updateSwap(tracked, remote)
        assertEquals(2, delivered.size)
        detach()
        feed.publish(tracked, remote, BigDecimal.TEN)
        assertEquals(2, delivered.size)
        access.beginReset()
        repository.updateSwap(tracked, remote)
        // A late observer may still claim ownership. The write gate must reject its stale generation too.
        val stale = TrackedSwap(saved, owner, version) { true }
        assertFailsWith<IllegalStateException> { repository.updateSwap(stale, remote) }
        coVerify(exactly = 2) {
            metadataDataSource.updateSwap(
                "deposit", any(), any(), any(), any(), any(), key, BigDecimal.TEN, false, null, expectedIds, any()
            )
        }
    }
}
