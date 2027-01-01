package co.electriccoin.zcash.ui.common.datasource

import android.content.Context
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.metadata.AccountMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AnnotationMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.BookmarkMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.ApprovedSwapAsset
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapsMetadataV3
import co.electriccoin.zcash.ui.common.provider.MetadataProviderImpl
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProviderImpl
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataEncryptorImpl
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataSerializer
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.util.SecretBytes
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [MetadataDataSourceImpl] end to end over real files: the real storage provider over a temporary
 * directory, the real provider and the real encryptor, with a hardware-wallet style key that has
 * more than one entry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MetadataDataSourceFileTest {
    private val filesDir = createTempDirectory("metadata-data-source-file-test").toFile()
    private val metadataDir = File(filesDir, "metadata")
    private val key = metadataKey(0, 1)
    private val canonicalName = key.fileIdentifiers()[0]
    private val legacyName = key.fileIdentifiers()[1]
    private val storageProvider =
        MetadataStorageProviderImpl(
            context =
                mockk<Context> {
                    every { filesDir } returns this@MetadataDataSourceFileTest.filesDir
                },
            directorySync = {},
        )
    private val metadataProvider =
        MetadataProviderImpl(
            metadataEncryptor = MetadataEncryptorImpl(MetadataSerializer()),
            directorySync = {}
        )
    private val swapAssets = mutableMapOf<String, SimpleSwapAsset>()
    @AfterTest
    fun deleteTempDir() {
        filesDir.deleteRecursively()
    }

    @Test
    fun aLegacyFileUnderALaterKeyIsMergedIntoTheCanonicalFileAndDeleted() =
        runTest {
            write(canonicalName, metadata(lastUpdated = 1, annotations = listOf(note("tx1", "canonical", 1))))
            write(legacyName, metadata(lastUpdated = 2, bookmarked = listOf(bookmark("tx2", 2))), metadataKey(1))

            val result = dataSource().observe(key).first { it != null }

            val expected =
                metadata(
                    lastUpdated = 2,
                    annotations = listOf(note("tx1", "canonical", 1)),
                    bookmarked = listOf(bookmark("tx2", 2))
                )
            assertEquals(expected, result)
            assertEquals(listOf(canonicalName), fileNames())
            assertEquals(expected, read(canonicalName))
            assertEquals(listOf(File(metadataDir, canonicalName)), storageProvider.getStorageFiles(key))
            assertEquals(expected, dataSource().observe(key).first { it != null })
        }

    @Test
    fun anUndecodableCanonicalFileIsSetAsideThenAFreshOneIsWrittenAndTheOldOneMergedBack() =
        runTest {
            val otherKey = metadataKey(9)
            write(canonicalName, metadata(lastUpdated = 1, read = listOf("old")), otherKey)
            val dataSource = dataSource()
            val emitted = collectEmissions(dataSource, key)

            assertEquals(listOf(emptyList()), emitted.map { it?.accountMetadata?.read })
            val setAsideName = fileNames().single()
            assertTrue(setAsideName.startsWith("$canonicalName.undecodable-"))

            dataSource.markTxMemoAsRead("new", key)
            runCurrent()

            assertEquals(listOf(listOf("new")), emitted.drop(1).map { it?.accountMetadata?.read })
            assertEquals(listOf(canonicalName, setAsideName), fileNames())
            assertEquals(listOf("new"), read(canonicalName).accountMetadata.read)

            val keyThatDecodesTheOldFile = metadataKey(0, 1, 9)
            val merged = dataSource.observe(keyThatDecodesTheOldFile).first { it != null }

            assertEquals(setOf("old", "new"), merged?.accountMetadata?.read?.toSet())
            assertEquals(listOf(canonicalName), fileNames())
        }

    @Test
    fun deleteWipesEveryFileOfTheKeyAndEmitsNull() =
        runTest {
            write(canonicalName, metadata(lastUpdated = 1))
            val dataSource = dataSource()
            val emitted = collectEmissions(dataSource, key)
            write(legacyName, metadata(lastUpdated = 1), metadataKey(1))
            File(metadataDir, "$canonicalName.undecodable-5").writeText("aside")
            File(metadataDir, "$canonicalName.tmp").writeText("partial")
            File(metadataDir, "unrelated").writeText("other")

            dataSource.delete()
            runCurrent()

            assertEquals(listOf("unrelated"), fileNames())
            assertNull(emitted.last())
        }

    @Test
    fun clearingABookmarkKeepsAnUnbookmarkedEntry() =
        runTest {
            val dataSource = dataSource()

            dataSource.setTxBookmarked("tx1", key, true)
            assertEquals(listOf(true), read(canonicalName).accountMetadata.bookmarked.map { it.isBookmarked })

            dataSource.setTxBookmarked("tx1", key, false)
            val bookmarks = read(canonicalName).accountMetadata.bookmarked
            assertEquals(listOf("tx1" to false), bookmarks.map { it.txId to it.isBookmarked })
        }

    @Test
    fun aNoteIsCreatedUpdatedAndDeletedInPlace() =
        runTest {
            val dataSource = dataSource()

            dataSource.replaceTxNote("tx1", key, null, "first")
            dataSource.replaceTxNote("tx1", key, "first", "second")
            assertFalse(dataSource.replaceTxNote("tx1", key, "first", null))
            assertFalse(dataSource.replaceTxNote("tx1", key, "first", "stale"))
            assertEquals(listOf("tx1" to "second"), notes())

            dataSource.replaceTxNote("tx1", key, "second", null)
            assertEquals(listOf("tx1" to null), notes())
        }

    @Test
    fun markingAMemoAsReadTwiceKeepsOneEntry() =
        runTest {
            val dataSource = dataSource()

            dataSource.markTxMemoAsRead("tx1", key)
            dataSource.markTxMemoAsRead("tx1", key)

            assertEquals(listOf("tx1"), read(canonicalName).accountMetadata.read)
        }

    @Test
    fun aDuplicateCannotReplaceTheOriginalSwapAndStatusUpdatesStillWork() =
        runTest {
            val dataSource = dataSource()

            markSwap(dataSource, provider = "first", mode = SwapMode.EXACT_OUTPUT)
            assertEquals(
                listOf(false),
                storedSwaps().swapIds.map { it.exactInput }
            )
            assertFalse(markSwap(dataSource, provider = "second", mode = SwapMode.EXACT_INPUT))
            val markedAt = storedSwaps().swapIds.single().lastUpdated
            assertEquals(null, storedSwaps().swapIds.single().refund)
            dataSource.updateSwap(
                depositAddress = "deposit",
                amountOutFormatted = BigDecimal.TEN,
                refund = BigDecimal("0.00012345"),
                status = SwapStatus.SUCCESS,
                mode = SwapMode.EXACT_OUTPUT,
                origin = swapAsset("zec", "zec"),
                destination = swapAsset("btc", "btc"),
                key = key
            )
            dataSource.updateSwap(
                depositAddress = "unknown",
                amountOutFormatted = BigDecimal.ONE,
                status = SwapStatus.FAILED,
                mode = SwapMode.EXACT_INPUT,
                origin = swapAsset("zec", "zec"),
                destination = swapAsset("btc", "btc"),
                key = key
            )

            val swap = storedSwaps().swapIds.single()
            assertEquals(markedAt, swap.lastUpdated)
            assertEquals(BigDecimal("0.00012345"), swap.refund)
            assertEquals("deposit", swap.depositAddress)
            assertEquals("first", swap.provider)
            assertEquals(SwapStatus.SUCCESS, swap.status)
            assertEquals(BigDecimal.TEN, swap.amountOutFormatted)
            assertEquals(false, swap.exactInput)
            assertEquals("btc", swap.toAsset.token)
        }

    @Test
    fun theSwapAssetHistoryPutsTheLatestFirstAndKeepsTen() =
        runTest {
            val dataSource = dataSource()

            ((0..10).toList() + 5).forEachIndexed { index, token ->
                assertTrue(markSwap(
                    dataSource, "test", SwapMode.EXACT_INPUT, "reservation-$index",
                    deposit = "deposit-$index", destination = swapAsset("token$token", "chain")
                ))
            }
            assertFalse(markSwap(
                dataSource, "test", SwapMode.EXACT_INPUT, "duplicate",
                deposit = "deposit-0", destination = swapAsset("ignored", "chain")
            ))
            val expected = listOf(5, 10, 9, 8, 7, 6, 4, 3, 2, 1).map { "token$it:chain" }
            assertEquals(expected, storedSwaps().lastUsedAssetHistory.toList())
        }

    @Test
    fun anObserverIgnoresUpdatesForOtherKeys() =
        runTest {
            val sameSizeKey = metadataKey(2, 3)
            val shorterKey = metadataKey(4)
            val dataSource = dataSource()
            val emitted = collectEmissions(dataSource, key)

            dataSource.markTxMemoAsRead("other", sameSizeKey)
            dataSource.markTxMemoAsRead("shorter", shorterKey)
            dataSource.markTxMemoAsRead("own", key)
            runCurrent()

            assertEquals(listOf(emptyList(), listOf("own")), emitted.map { it?.accountMetadata?.read })
        }

    @Test
    fun aFailedReadNeverDeletesTheFile() =
        runTest {
            File(metadataDir.apply { mkdirs() }, legacyName).writeText("not encrypted metadata")

            dataSource().observe(key).first { it != null }

            assertEquals("not encrypted metadata", File(metadataDir, legacyName).readText())
            assertFalse(File(metadataDir, canonicalName).length() > 0)
        }

    private fun TestScope.dataSource() =
        MetadataDataSourceImpl(
            metadataStorageProvider = storageProvider,
            metadataProvider = metadataProvider,
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

    /**
     * Collects everything [dataSource] emits for [key] after the initial null and runs the
     * collector until it waits for updates.
     */
    private fun TestScope.collectEmissions(dataSource: MetadataDataSourceImpl, key: MetadataKey): List<MetadataV3?> {
        val emitted = mutableListOf<MetadataV3?>()
        backgroundScope.launch {
            dataSource.observe(key).drop(1).collect { emitted += it }
        }
        runCurrent()
        return emitted
    }

    @Test
    fun staleObserverCannotReplaceDiscoveredPaymentWithInputSuccess() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_INPUT)
        val nativeZec = mockk<ZecSimpleSwapAsset> {
            every { tokenTicker } returns "zec"
            every { chainTicker } returns "zec"
        }
        suspend fun report(status: SwapStatus, mode: SwapMode) = source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal.ONE,
            status = status,
            mode = mode,
            origin = nativeZec,
            destination = swapAsset("usdc", "near"),
            key = key
        )
        assertTrue(report(SwapStatus.PROCESSING, SwapMode.EXACT_OUTPUT))
        assertFalse(report(SwapStatus.SUCCESS, SwapMode.EXACT_INPUT))
        assertEquals(SwapStatus.PROCESSING, storedSwaps().swapIds.single().status)
        assertTrue(report(SwapStatus.FAILED, SwapMode.EXACT_OUTPUT))
        assertTrue(report(SwapStatus.REFUNDED, SwapMode.EXACT_INPUT))
        assertFalse(report(SwapStatus.PROCESSING, SwapMode.EXACT_OUTPUT))
        assertFalse(report(SwapStatus.EXPIRED, SwapMode.EXACT_OUTPUT))
        assertFalse(report(SwapStatus.FAILED, SwapMode.EXACT_OUTPUT))
        assertEquals(SwapStatus.REFUNDED, storedSwaps().swapIds.single().status)
    }

    @Test
    fun refundCorrectionsFollowProviderTimeAcrossReopen() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_INPUT)
        val initial = storedSwaps().swapIds.single().lastUpdated
        val first = initial.plusSeconds(5)
        val later = first.plusNanos(1)
        val delivered = mutableListOf<BigDecimal?>()
        suspend fun report(at: Instant?, amount: BigDecimal?) = dataSource().updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal.ONE,
            status = SwapStatus.REFUNDED,
            mode = SwapMode.EXACT_INPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key,
            refund = amount,
            statusUpdatedAt = at,
            onSaved = { delivered.add(it) },
        )
        assertTrue(report(later, BigDecimal.TEN))
        assertFalse(report(first, BigDecimal.ZERO))
        assertEquals(BigDecimal.TEN, storedSwaps().swapIds.single().refund)
        assertTrue(report(null, null))
        assertFalse(report(first, BigDecimal.ZERO))
        assertTrue(report(later, BigDecimal.ONE))
        assertTrue(report(later.plusSeconds(1), BigDecimal.ZERO))
        val saved = storedSwaps().swapIds.single()
        assertEquals(initial, saved.lastUpdated)
        assertEquals(later.plusSeconds(1), saved.lastDatedReport)
        assertNull(saved.copy(providerUpdate = "unknown").lastDatedReport)
        assertEquals(BigDecimal.ZERO, saved.refund)
        assertEquals(listOf(BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ZERO), delivered)
    }

    @Test
    fun partialRefundCorrectsLegacySuccessButCannotReopenVerifiedSuccess() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_OUTPUT)
        val existing = read(canonicalName)
        val account = existing.accountMetadata
        val legacy = account.swaps.swapIds.single().copy(
            status = SwapStatus.SUCCESS, amountOutFormatted = BigDecimal("1.5"), approvedOutput = null,
        )
        val swaps = account.swaps.copy(swapIds = listOf(legacy))
        write(canonicalName, existing.copy(accountMetadata = account.copy(swaps = swaps)))
        val refund = BigDecimal("0.1")
        val delivered = mutableListOf<BigDecimal?>()
        suspend fun report(status: SwapStatus, amount: String, returned: BigDecimal?) = source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal(amount),
            status = status,
            mode = SwapMode.EXACT_OUTPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key,
            refund = returned,
            onSaved = { delivered.add(it) },
        )
        assertFalse(report(SwapStatus.PENDING, "1.5", null))
        assertTrue(report(SwapStatus.PROCESSING, "1.5", null))
        assertEquals(SwapStatus.PROCESSING, storedSwaps().swapIds.single().status)
        assertNull(storedSwaps().swapIds.single().refund)
        write(canonicalName, existing.copy(accountMetadata = account.copy(swaps = swaps)))
        assertTrue(report(SwapStatus.PROCESSING, "1.5", refund))
        assertEquals(SwapStatus.PROCESSING, storedSwaps().swapIds.single().status)
        assertEquals(refund, storedSwaps().swapIds.single().refund)
        assertTrue(report(SwapStatus.SUCCESS, "2", null))
        assertFalse(report(SwapStatus.PROCESSING, "1.5", refund))
        assertFalse(report(SwapStatus.EXPIRED, "0", null))
        assertFalse(report(SwapStatus.FAILED, "0", null))
        assertEquals(listOf(null, refund, refund), delivered)
        assertTrue(storedSwaps().swapIds.single().outputVerified)
        assertEquals(SwapStatus.SUCCESS, storedSwaps().swapIds.single().status)
    }

    @Test
    fun legacyExactOutputSurvivesAnInterimInputReport() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_OUTPUT)
        source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal.ONE,
            status = SwapStatus.PROCESSING,
            mode = SwapMode.EXACT_INPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key
        )
        assertEquals(false, storedSwaps().swapIds.single().exactInput)
    }

    @Test
    fun interimReportCannotReplaceReservedPaymentTargetOrMode() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_OUTPUT, "approval")
        source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal("1.5"),
            status = SwapStatus.PROCESSING,
            mode = SwapMode.EXACT_INPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key
        )
        val restored = storedSwaps().swapIds.single()
        assertFalse(restored.payoutUnconfirmed)
        assertEquals("recipient-hash", restored.approvedRecipientHash)
        assertEquals(ApprovedSwapAsset("test:pay", 6, "contract"), restored.approvedDestination)
        assertEquals(false, restored.exactInput)
        assertEquals(BigDecimal("2"), restored.approvedOutput)
        assertEquals(BigDecimal("1.5"), restored.amountOutFormatted)
    }

    @Test
    fun outgoingMinimumSurvivesAnInterimReport() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_INPUT, "approval", minimum = BigDecimal("1.97"))
        suspend fun report(status: SwapStatus, warning: Boolean = false) = source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = if (status == SwapStatus.SUCCESS) BigDecimal.TEN else BigDecimal.ONE,
            status = status,
            mode = SwapMode.EXACT_INPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key,
            payoutUnconfirmed = warning,
        )
        assertTrue(report(SwapStatus.PROCESSING, warning = true))
        assertFalse(report(SwapStatus.PROCESSING))
        assertFalse(report(SwapStatus.PENDING))
        val saved = storedSwaps().swapIds.single()
        assertEquals(BigDecimal.ONE, saved.amountOutFormatted)
        assertEquals(BigDecimal("1.97"), saved.approvedOutput)
        assertTrue(saved.payoutUnconfirmed)
        assertTrue(report(SwapStatus.SUCCESS))
        assertFalse(storedSwaps().swapIds.single().payoutUnconfirmed)
    }

    @Test
    fun incomingDeadlineSurvivesAStatusChangeAndCannotBeExtendedByReusingTheAddress() = runTest {
        val source = dataSource()
        val input = swapAsset("btc", "btc")
        val output = swapAsset("zec", "zec")
        val deadline = 1800000123456L
        suspend fun save(time: Long) = source.reserveSwap(
            pending("near", SwapMode.FLEX_INPUT, output).copy(
                fromAsset = MetadataSimpleSwapAssetV3("btc", "btc"),
                originalDepositDeadlineMillis = time,
                originalMinimumDeposit = BigDecimal("0.12345678"),
                approvedRefundHash = "synthetic-hash",
            ),
            key,
        )
        assertTrue(save(deadline))
        assertFalse(save(deadline + 1000))
        assertTrue(source.updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal.ONE,
            status = SwapStatus.INCOMPLETE_DEPOSIT,
            mode = SwapMode.FLEX_INPUT,
            origin = input,
            destination = output,
            key = key,
        ))
        val record = storedSwaps().swapIds.single()
        assertEquals(deadline, record.originalDepositDeadlineMillis)
        assertEquals(BigDecimal("0.12345678"), record.originalMinimumDeposit)
        assertEquals("synthetic-hash", record.approvedRefundHash)
        suspend fun refund(hash: String?, seconds: Long, outcome: SwapStatus = SwapStatus.REFUNDED) =
            dataSource().updateSwap(
                depositAddress = "deposit",
                amountOutFormatted = BigDecimal.ONE,
                status = outcome,
                refund = BigDecimal.ONE,
                mode = SwapMode.FLEX_INPUT,
                origin = input,
                destination = output,
                key = key,
                statusUpdatedAt = record.lastUpdated.plusSeconds(seconds),
                references = SwapReportReferences(refundAddressHash = hash),
            )
        assertTrue(refund("different", 0, SwapStatus.PROCESSING))
        assertTrue(storedSwaps().swapIds.single().refundAddressConflict)
        assertTrue(refund("synthetic-hash", 1, SwapStatus.FAILED))
        assertFalse(storedSwaps().swapIds.single().refundAddressConflict)
        assertTrue(refund("different", 2))
        assertFalse(refund("synthetic-hash", 1))
        assertTrue(refund(null, 3))
        assertTrue(storedSwaps().swapIds.single().refundAddressConflict)
        assertTrue(refund("synthetic-hash", 4, SwapStatus.SUCCESS))
        assertFalse(storedSwaps().swapIds.single().refundAddressConflict)
        assertTrue(refund("different", 5, SwapStatus.SUCCESS))
        assertTrue(storedSwaps().swapIds.single().refundAddressConflict)
    }

    @Test
    fun onlyTheLatestAcceptedReportSuppliesTransactionSearchMatchesAfterReopen() = runTest {
        val source = dataSource()
        markSwap(source, "near", SwapMode.EXACT_INPUT)
        val at = storedSwaps().swapIds.single().lastUpdated
        suspend fun report(time: Instant, ids: List<String>) = dataSource().updateSwap(
            depositAddress = "deposit",
            amountOutFormatted = BigDecimal.ONE,
            status = SwapStatus.PROCESSING,
            mode = SwapMode.EXACT_INPUT,
            origin = swapAsset("zec", "zec"),
            destination = swapAsset("usdc", "near"),
            key = key,
            statusUpdatedAt = time,
            references = SwapReportReferences(ids),
        )
        assertTrue(storedSwaps().swapIds.single().reportedIdHashes.isEmpty())
        assertTrue(report(at, listOf("current")))
        assertFalse(report(at.minusSeconds(1), listOf("older")))
        assertEquals(listOf("current"), storedSwaps().swapIds.single().reportedIdHashes)
        assertTrue(report(at.plusSeconds(1), listOf("correction")))
        assertEquals(listOf("correction"), storedSwaps().swapIds.single().reportedIdHashes)
    }

    private suspend fun markSwap(
        dataSource: MetadataDataSourceImpl,
        provider: String,
        mode: SwapMode,
        reservation: String? = null,
        deposit: String = "deposit",
        minimum: BigDecimal? = null,
        destination: SimpleSwapAsset = swapAsset("usdc", "near"),
    ) =
        dataSource.reserveSwap(
            pending(provider, mode, destination).copy(
                depositAddress = deposit,
                amountOutFormatted = if (reservation == null) BigDecimal.ONE else BigDecimal("2"),
                fundingReservation = reservation,
                approvedRecipientHash = reservation?.let { "recipient-hash" },
                approvedDestination = reservation?.let { ApprovedSwapAsset("test:pay", 6, "contract") },
                approvedOutput = if (reservation != null && mode == SwapMode.EXACT_OUTPUT) BigDecimal("2") else minimum,
            ),
            key,
        )

    private fun pending(provider: String, mode: SwapMode, destination: SimpleSwapAsset) = SwapMetadataV3(
        depositAddress = "deposit",
        provider = provider,
        lastUpdated = Instant.now(),
        fromAsset = MetadataSimpleSwapAssetV3("zec", "zec"),
        toAsset = MetadataSimpleSwapAssetV3(destination.tokenTicker, destination.chainTicker),
        totalFees = Zatoshi(1),
        totalUSDFeesInternal = BigDecimal.ONE,
        exactInput = mode == SwapMode.EXACT_INPUT,
        amountOutFormatted = BigDecimal.ONE,
        status = SwapStatus.PENDING,
    )

    private fun storedSwaps() = read(canonicalName).accountMetadata.swaps

    private fun notes() = read(canonicalName).accountMetadata.annotations.map { it.txId to it.content }

    private fun fileNames() = metadataDir.list().orEmpty().sorted()

    private fun write(name: String, metadata: MetadataV3, writeKey: MetadataKey = key) {
        metadataDir.mkdirs()
        metadataProvider.writeMetadataToFile(File(metadataDir, name), metadata, writeKey)
    }

    private fun read(name: String) = metadataProvider.readMetadataFromFile(File(metadataDir, name), key)

    private fun swapAsset(token: String, chain: String) =
        swapAssets.getOrPut("$token:$chain") {
            mockk<SimpleSwapAsset> {
                every { tokenTicker } returns token
                every { chainTicker } returns chain
            }
        }

    private fun metadata(
        lastUpdated: Long,
        bookmarked: List<BookmarkMetadataV3> = emptyList(),
        read: List<String> = emptyList(),
        annotations: List<AnnotationMetadataV3> = emptyList(),
    ) = MetadataV3(
        lastUpdated = Instant.ofEpochSecond(lastUpdated),
        accountMetadata =
            AccountMetadataV3(
                bookmarked = bookmarked,
                read = read,
                annotations = annotations,
                swaps = SwapsMetadataV3(swapIds = emptyList(), lastUsedAssetHistory = emptySet())
            )
    )

    private fun note(txId: String, content: String, lastUpdated: Long) =
        AnnotationMetadataV3(txId = txId, content = content, lastUpdated = Instant.ofEpochSecond(lastUpdated))

    private fun bookmark(txId: String, lastUpdated: Long) =
        BookmarkMetadataV3(txId = txId, lastUpdated = Instant.ofEpochSecond(lastUpdated), isBookmarked = true)

    private fun metadataKey(vararg seeds: Int) =
        MetadataKey(
            bytes =
                seeds.map { seed ->
                    SecretBytes.copyFrom(ByteArray(SEED_SIZE) { (it + seed).toByte() }, InsecureSecretKeyAccess.get())
                }
        )

    private companion object {
        const val SEED_SIZE = 32
    }
}
