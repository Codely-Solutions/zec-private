package co.electriccoin.zcash.ui.common.repository

import androidx.compose.ui.graphics.Color
import co.electriccoin.zcash.ui.common.model.metadata.AnnotationMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.BookmarkMetadataV3
import co.electriccoin.zcash.ui.common.usecase.ActivityData
import co.electriccoin.zcash.ui.common.usecase.GetActivitiesUseCase
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.common.usecase.SwapActivityPolling
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSource
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.metadata.AccountAppearanceMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AccountMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataAccess
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapsMetadataV3
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [MetadataRepositoryImpl]'s selected-account readers: the swap history and the swap list follow the
 * selection to the newly selected account's entry in the shared map, while an account's colour
 * follows that account alone, whichever account is selected.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MetadataRepositorySelectedAccountTest {
    private val first = account<ZodlAccount>(FIRST_UUID)
    private val second = account<ViewOnlyAccount>(SECOND_UUID)
    private val firstKey = mockk<MetadataKey>()
    private val secondKey = mockk<MetadataKey>()
    private val selection = MutableStateFlow<WalletAccount?>(first)
    private val firstMetadata =
        MutableStateFlow<MetadataV3?>(metadata(history = setOf(FIRST_ASSET), swap = FIRST_SWAP, color = FIRST_COLOR))
    private val secondMetadata =
        MutableStateFlow<MetadataV3?>(metadata(history = setOf(SECOND_ASSET), swap = SECOND_SWAP, color = SECOND_COLOR))

    private val assets =
        listOf(FIRST_ASSET, SECOND_ASSET, "zec:zec", "usdc:near").associateWith { mockk<SimpleSwapAsset>(name = it) }

    private var firstReader = { firstMetadata }
    private var failConfirmation = false
    private var failFirstKey = false
    private var firstKeyReads = 0
    private val repository =
        MetadataRepositoryImpl(
            accountDataSource =
                mockk<AccountDataSource> {
                    every { selectedAccount } returns selection
                    every { selectionChecks } returns selection.map { Unit }
                    coEvery { confirmSelection(any()) } answers {
                        check(!failConfirmation)
                        val owner = firstArg<WalletAccount>()
                        ConfirmedAccountSelection { selection.value === owner }.takeIf { it.canOperate() }
                    }
                    every { allAccounts } returns MutableStateFlow(listOf(first, second))
                },
            metadataDataSource =
                mockk<MetadataDataSource>(relaxed = true) {
                    every { observe(firstKey, 0L) } answers { firstReader() }
                    every { observe(secondKey, 0L) } returns secondMetadata
                },
            metadataKeyStorageProvider =
                mockk<MetadataKeyStorageProvider> {
                    coEvery { get(FIRST_UUID) } answers {
                        firstKeyReads++
                        check(!failFirstKey) { "Local storage unavailable" }
                        firstKey
                    }
                    coEvery { get(SECOND_UUID) } returns secondKey
                },
            persistableWalletProvider = mockk(),
            simpleSwapAssetProvider =
                mockk<SimpleSwapAssetProvider> {
                    every { get(any(), any()) } answers { asset("${firstArg<String>()}:${secondArg<String>()}") }
                }
        )

    @Test
    fun incompleteRecordsKeepTheNoteOwnerOnlyWhenTheCanonicalFileIsWritable() = runTest {
        val transaction = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32))
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
        }
        val original = checkNotNull(firstMetadata.value)
        firstMetadata.value = original.copy(access = MetadataAccess.PARTIAL)
        val stream = repository.observeTransactionMetadata(transaction).produceIn(backgroundScope)
        val partial = stream.receive()
        assertTrue(partial.incompleteRead)
        assertEquals(FIRST_UUID, partial.noteOwner?.accountUuid)
        firstMetadata.value = original.copy(access = MetadataAccess.READ_ONLY)
        assertEquals(null, stream.receive().noteOwner)
    }

    @Test
    fun retryHistoryRecoversWhileTheActivityListStaysOpen() = runTest {
        val partial = checkNotNull(firstMetadata.value).copy(access = MetadataAccess.PARTIAL)
        val initial = MutableStateFlow<MetadataV3?>(partial)
        var reads = 0
        firstReader = { if (++reads == 1) initial else firstMetadata }
        val snapshots = repository.observeActivityMetadata().dropWhile { it == null }.produceIn(backgroundScope)
        val retry = checkNotNull(snapshots.receive()?.retryHistory)
        retry()
        assertTrue(checkNotNull(snapshots.receive()).retryHistory == null)
        assertEquals(2, reads)
    }

    @Test
    fun reopeningDetailsCanReplaceAPartialReadWhileActivityRemainsSubscribed() = runTest {
        val transaction = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32))
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
        }
        val partial = checkNotNull(firstMetadata.value).copy(access = MetadataAccess.PARTIAL)
        val initial = MutableStateFlow<MetadataV3?>(partial)
        val original = firstMetadata
        var reads = 0
        firstReader = { if (++reads == 1) initial else original }
        val active = repository.metadata.dropWhile { FIRST_UUID !in it }.produceIn(backgroundScope)
        assertTrue(checkNotNull(active.receive()[FIRST_UUID]).incompleteRead)
        val recovered = repository.observeTransactionMetadata(transaction).first { !it.incompleteRead }
        assertEquals(FIRST_SWAP, recovered.swapMetadata?.depositAddress)
        assertEquals(2, reads)
    }

    @Test
    fun activityCanRecoverTheFirstFailedKeyWithoutOpeningDetails() = runTest {
        fun memo(seed: Byte) = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32) { seed })
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
            every { timestamp } returns Instant.EPOCH
            every { memoCount } returns 1
        }
        val read = memo(1)
        val unread = memo(2)
        val initial = checkNotNull(firstMetadata.value)
        firstMetadata.value = initial.copy(
            accountMetadata = initial.accountMetadata.copy(read = listOf(read.id.txIdString()))
        )
        failFirstKey = true
        val rows = MutableStateFlow<List<Transaction>?>(listOf(read, unread))
        val transactions = mockk<TransactionRepository> { every { this@mockk.transactions } returns rows }
        repository.metadata.produceIn(backgroundScope)
        val results = GetActivitiesUseCase(transactions, repository).observe()
        val failed = results.first { it.retryHistory != null }
        val before = checkNotNull(failed.rows).filterIsInstance<ActivityData.ByTransaction>()
        assertEquals(2, before.size)
        assertTrue(before.none { it.isUnread(Instant.EPOCH) })
        val complete = checkNotNull(firstMetadata.value)
        firstMetadata.value = initial.copy(access = MetadataAccess.READ_ONLY)
        failFirstKey = false
        checkNotNull(failed.retryHistory).invoke()
        repository.metadata.first { FIRST_UUID in it }
        val fallback = results.first { it.retryHistory != null }
        val incomplete = checkNotNull(fallback.rows).filterIsInstance<ActivityData.ByTransaction>()
        assertEquals(2, incomplete.size)
        assertTrue(incomplete.none { it.isUnread(Instant.EPOCH) })
        firstMetadata.value = complete
        val recovered = results.first { it.rows != null && it.retryHistory == null }
        val after = checkNotNull(recovered.rows).filterIsInstance<ActivityData.ByTransaction>()
        assertEquals(2, after.size)
        assertEquals(unread, after.single { it.isUnread(Instant.EPOCH) }.transaction)
        assertEquals(2, firstKeyReads)
    }

    @Test
    fun reopeningDetailsRetriesAFailedKeyWhileAnotherReaderKeepsTheRepositoryAlive() = runTest {
        val transaction = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32))
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
        }
        failFirstKey = true
        val active = repository.metadata.dropWhile { SECOND_UUID !in it }.produceIn(backgroundScope)
        assertEquals(null, active.receive()[FIRST_UUID])
        // The other account can load before the first account has even attempted key access.
        repository.observeActivityMetadata().first { it?.retryHistory != null }
        assertEquals(1, firstKeyReads)
        failFirstKey = false
        val recovered = repository.observeTransactionMetadata(transaction).first()
        assertEquals(FIRST_SWAP, recovered.swapMetadata?.depositAddress)
        assertEquals(2, firstKeyReads)
        assertEquals(firstMetadata.value, active.receive()[FIRST_UUID])
    }

    @Test
    fun transactionSnapshotDoesNotReadTheNewlySelectedAccountsSwap() = runTest {
        val transaction = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32))
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
        }
        selection.value = second
        val snapshot = repository.observeTransactionMetadata(transaction).first()
        assertEquals(FIRST_UUID, snapshot.noteOwner?.accountUuid)
        assertEquals(FIRST_SWAP, snapshot.swapMetadata?.depositAddress)
    }

    @Test
    fun pendingPaymentsLeadHistoryEvenWhenBlockTimesPassUtcMidnight() = runTest {
        fun row(index: Int, time: Instant?, tx: SendTransaction): SendTransaction {
            every { tx.id } returns TransactionId.new(ByteArray(32) { index.toByte() })
            every { tx.recipient } returns FIRST_SWAP
            every { tx.accountUuid } returns FIRST_UUID
            every { tx.timestamp } returns time
            return tx
        }
        val mined = row(1, Instant.parse("2100-01-02T01:00:00Z"), mockk<SendTransaction.Success>())
        val earlier = row(2, Instant.parse("2100-01-01T23:00:00Z"), mockk<SendTransaction.Success>())
        val pending = row(3, null, mockk<SendTransaction.Pending>())
        val other = row(4, null, mockk<SendTransaction.Pending>())
        val failed = (5..9).map { row(it, null, mockk<SendTransaction.Failed>()) }
        val rows = MutableStateFlow<List<Transaction>?>(failed + listOf(earlier, pending, mined, other))
        val transactions = mockk<TransactionRepository> { every { this@mockk.transactions } returns rows }
        val history = GetActivitiesUseCase(transactions, repository).observe().first { it.rows != null }.rows
        assertEquals(
            listOf(other, pending) + failed.reversed() + listOf(mined, earlier),
            history?.map { (it as ActivityData.ByTransaction).transaction }
        )
    }

    @Test
    fun historyClearsWhileThePreviousAccountsTransactionsAreReplayed() = runTest {
        val id = TransactionId.new(ByteArray(32))
        fun row(owner: AccountUuid, address: String) = mockk<SendTransaction.Success> {
            every { this@mockk.id } returns id
            every { recipient } returns address
            every { accountUuid } returns owner
            every { timestamp } returns Instant.EPOCH
        }
        val rows = MutableStateFlow<List<Transaction>?>(listOf(row(FIRST_UUID, FIRST_SWAP)))
        val transactions = mockk<TransactionRepository> { every { this@mockk.transactions } returns rows }
        val activity = GetActivitiesUseCase(transactions, repository).observe().dropWhile { it.rows == null }
            .produceIn(backgroundScope)
        fun owner(list: List<ActivityData>?) =
            (list?.single() as ActivityData.ByTransaction).metadata.noteOwner?.accountUuid
        assertEquals(FIRST_UUID, owner(activity.receive().rows))
        selection.value = second
        assertEquals(null, activity.receive().rows)
        rows.value = listOf(row(SECOND_UUID, SECOND_SWAP))
        assertEquals(SECOND_UUID, owner(activity.receive().rows))
    }

    @Test
    fun historyIndexMatchesIndividualLookupsEvenForRepeatedKeys() = runTest {
        val row = mockk<SendTransaction.Success> {
            every { id } returns TransactionId.new(ByteArray(32))
            every { recipient } returns FIRST_SWAP
            every { accountUuid } returns FIRST_UUID
        }
        val id = row.id.txIdString()
        val old = checkNotNull(firstMetadata.value)
        firstMetadata.value = old.copy(
            accountMetadata = old.accountMetadata.copy(
                bookmarked = listOf(true, false).map { BookmarkMetadataV3(id, Instant.EPOCH, it) },
                read = listOf(id),
                annotations = listOf("first", "second").map { AnnotationMetadataV3(id, it, Instant.EPOCH) }
            )
        )
        val snapshot = checkNotNull(repository.observeActivityMetadata().first { it != null })
        val expected = repository.observeTransactionMetadata(row).first()
        assertEquals("first", expected.note)
        assertEquals(expected, snapshot.lookup(row))
    }

    @Test
    fun invalidRecentChoicesDoNotHideGoodSuggestionsOrDuplicateACurrency() = runTest {
        val history = setOf("btc", ":btc", FIRST_ASSET, "BTC:BTC", "eth:", "btc:eth:sol", SECOND_ASSET)
        firstMetadata.value = metadata(history, FIRST_SWAP, FIRST_COLOR)
        val choices = repository.observeLastUsedAssetHistory().first { it != null }
        assertEquals(listOf(asset(FIRST_ASSET), asset(SECOND_ASSET)), choices?.toList())
        assertEquals(history, firstMetadata.value?.accountMetadata?.swaps?.lastUsedAssetHistory)
    }

    @Test
    fun openPickerReceivesTheNewOrderEvenWhenAccountsHaveTheSameAssets() = runTest {
        firstMetadata.value = metadata(setOf(FIRST_ASSET, SECOND_ASSET), FIRST_SWAP, FIRST_COLOR)
        secondMetadata.value = metadata(setOf(SECOND_ASSET, FIRST_ASSET), SECOND_SWAP, SECOND_COLOR)
        val seen = repository.observeLastUsedAssetHistory().dropWhile { it == null }.produceIn(backgroundScope)
        assertEquals(listOf(asset(FIRST_ASSET), asset(SECOND_ASSET)), seen.receive()?.toList())
        repository.metadata.first { FIRST_UUID in it && SECOND_UUID in it }

        selection.value = second

        assertEquals(listOf(asset(SECOND_ASSET), asset(FIRST_ASSET)), seen.receive()?.toList())
    }

    @Test
    fun swapHistoryFollowsTheSelectedAccount() =
        runTest {
            val seen = repository.observeLastUsedAssetHistory().dropWhile { it == null }.produceIn(backgroundScope)
            assertEquals(setOf(asset(FIRST_ASSET)), seen.receive())
            repository.metadata.first { FIRST_UUID in it && SECOND_UUID in it }

            selection.value = second

            assertEquals(setOf(asset(SECOND_ASSET)), repository.observeLastUsedAssetHistory().first())
            assertEquals(setOf(asset(SECOND_ASSET)), seen.receive())
        }

    @Test
    fun swapMetadataOfTheNewSelectionReplacesTheOld() =
        runTest {
            val seen = repository.observeActivityMetadata().dropWhile { it == null }.produceIn(backgroundScope)
            assertEquals(listOf(FIRST_SWAP), seen.receive()?.swaps?.depositAddresses())
            repository.metadata.first { FIRST_UUID in it && SECOND_UUID in it }

            selection.value = second

            assertEquals(listOf(SECOND_SWAP), repository.observeActivityMetadata().first()?.swaps?.depositAddresses())
            assertEquals(listOf(SECOND_SWAP), seen.receive()?.swaps?.depositAddresses())
        }

    @Test
    fun unavailableEngineRetriesOnlyForTheOriginalSelection() = runTest {
        every { first.isSelected } answers { selection.value === first }
        every { second.isSelected } answers { selection.value === second }
        // Keep the visible Activity subscription alive across virtual time and the real SDK dispatcher.
        repository.metadata.dropWhile { FIRST_UUID !in it }.produceIn(backgroundScope).receive()
        val polling = SwapActivityPolling(backgroundScope)
        var attempts = 0
        var resolved = 0
        fun show() = backgroundScope.launch {
            polling.start(FIRST_UUID, 0, FIRST_SWAP, { selection.value === first }) {
                attempts++
                val tracked = repository.trackedSwap(FIRST_SWAP) ?: return@start false
                if (tracked.current()) resolved++
                false
            }
        }
        failConfirmation = true
        show()
        runCurrent()
        assertEquals(0, resolved)
        failConfirmation = false
        advanceTimeBy(18_000)
        assertEquals(2, attempts)
        assertEquals(1, resolved)
        failConfirmation = true
        show()
        runCurrent()
        selection.value = second
        failConfirmation = false
        advanceTimeBy(18_000)
        assertEquals(3, attempts)
        assertEquals(1, resolved)
    }

    @Test
    fun statusPollingLosesAuthorityWhenSelectionChanges() = runTest {
        every { first.isSelected } answers { selection.value === first }
        every { second.isSelected } answers { selection.value === second }
        val tracked = checkNotNull(repository.trackedSwap(FIRST_SWAP))
        assertEquals(FIRST_SWAP, tracked.saved.depositAddress)
        assertEquals(first, tracked.account)
        assertEquals(true, tracked.current())
        selection.value = second
        assertEquals(false, tracked.current())
        assertEquals(null, repository.trackedSwap(FIRST_SWAP))
    }

    @Test
    fun observeColorFollowsOnlyItsAccount() =
        runTest {
            val seen = repository.observeColor(SECOND_UUID).dropWhile { it == null }.produceIn(backgroundScope)
            assertEquals(Color(SECOND_COLOR), seen.receive())

            selection.value = second
            selection.value = first
            firstMetadata.value = metadata(history = emptySet(), swap = FIRST_SWAP, color = OTHER_COLOR)
            repository.metadata.first { it[FIRST_UUID]?.accountMetadata?.appearance?.color == Color(OTHER_COLOR) }

            runCurrent()
            assertTrue(seen.tryReceive().isFailure)

            secondMetadata.value = metadata(history = emptySet(), swap = SECOND_SWAP, color = OTHER_COLOR)
            assertEquals(Color(OTHER_COLOR), seen.receive())
            assertEquals(Color(OTHER_COLOR), repository.observeColor(SECOND_UUID).first())
        }

    private fun asset(id: String): SimpleSwapAsset = assets.getValue(id)

    private fun List<TransactionSwapMetadata>.depositAddresses() = map { it.depositAddress }

    private inline fun <reified T : WalletAccount> account(uuid: AccountUuid) =
        mockk<T> { every { sdkAccount } returns Account.new(uuid) }

    private fun metadata(
        history: Set<String>,
        swap: String,
        color: Long
    ) = MetadataV3(
        lastUpdated = Instant.ofEpochSecond(1),
        accountMetadata =
            AccountMetadataV3(
                bookmarked = emptyList(),
                read = emptyList(),
                annotations = emptyList(),
                swaps = SwapsMetadataV3(swapIds = listOf(swap(swap)), lastUsedAssetHistory = history),
                appearance = AccountAppearanceMetadataV3(color = Color(color), lastUpdated = Instant.ofEpochSecond(1))
            )
    )

    private fun swap(depositAddress: String) =
        SwapMetadataV3(
            depositAddress = depositAddress,
            provider = "near",
            totalFees = Zatoshi(0),
            totalUSDFeesInternal = BigDecimal.ZERO,
            lastUpdated = Instant.ofEpochSecond(1),
            fromAsset = MetadataSimpleSwapAssetV3(token = "zec", chain = "zec"),
            toAsset = MetadataSimpleSwapAssetV3(token = "usdc", chain = "near"),
            exactInput = true,
            status = null,
            amountOutFormatted = null
        )

    private companion object {
        val FIRST_UUID: AccountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
        val SECOND_UUID: AccountUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
        const val FIRST_ASSET = "btc:btc"
        const val SECOND_ASSET = "eth:eth"
        const val FIRST_SWAP = "deposit-first"
        const val SECOND_SWAP = "deposit-second"
        const val FIRST_COLOR = 0xFF0088FF
        const val SECOND_COLOR = 0xFFBE38F3
        const val OTHER_COLOR = 0xFF22AA44
    }
}
