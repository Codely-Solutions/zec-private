package co.electriccoin.zcash.ui.common.datasource

import android.content.Context
import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.metadata.AccountAppearanceMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AccountMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AnnotationMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.BookmarkMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapsMetadataV3
import co.electriccoin.zcash.ui.common.provider.MetadataProvider
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.MetadataProviderImpl
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProvider
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProviderImpl
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.serialization.UnknownEncryptionVersionException
import co.electriccoin.zcash.ui.common.serialization.metadata.DecryptionException
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataEncryptor
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import co.electriccoin.zcash.ui.common.usecase.GetSwapStatusUseCase
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.util.SecretBytes
import io.mockk.CapturingSlot
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigDecimal
import java.nio.file.NoSuchFileException
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A hardware-wallet account can have more than one metadata file on disk (MOB-2039): these
 * verify that [MetadataDataSourceImpl] merges every existing file's contents back into the
 * canonical one instead of silently reading only whichever one the canonical name happens to
 * point at, that the merge resolves every conflict by the newer timestamp, and that no file is
 * ever lost to a failed write, an undecodable read or a failed listing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
class MetadataDataSourceTest {
    private val key = metadataKey(0, 1)
    private val canonicalFile = mockk<File>(relaxed = true)
    private val legacyFile = mockk<File>(relaxed = true)
    private val metadataStorageProvider =
        mockk<MetadataStorageProvider> {
            every { getOrCreateStorageFile(key) } returns canonicalFile
            every { getStorageFile(key) } returns canonicalFile
            every { sizeOf(any()) } returns 1L
            every { lastModifiedOf(any()) } returns 1L
        }
    private val metadataProvider = mockk<MetadataProvider>(relaxed = true)

    @Test
    fun anEmptyCanonicalFileMergedWithAPopulatedLegacyFileKeepsTheLegacyEntries() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1),
                    legacy = metadata(lastUpdated = 2, annotations = listOf(annotation("tx1", "legacy note", 2)))
                )

            assertEquals(listOf(annotation("tx1", "legacy note", 2)), result.accountMetadata.annotations)
        }

    @Test
    fun theNewerEntryWinsOnAnOverlappingTxId() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, annotations = listOf(annotation("tx1", "old note", 1))),
                    legacy = metadata(lastUpdated = 2, annotations = listOf(annotation("tx1", "new note", 2)))
                )

            assertEquals(listOf("new note"), result.accountMetadata.annotations.map { it.content })
        }

    @Test
    fun onlyTheCanonicalFileRemainsAfterAMerge() =
        runTest {
            val written = slot<MetadataV3>()
            every { metadataProvider.writeMetadataToFile(canonicalFile, capture(written), key) } just Runs

            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, read = listOf("r1")),
                    legacy = metadata(lastUpdated = 2, annotations = listOf(annotation("tx1", "legacy note", 2)))
                )

            val expected =
                metadata(
                    lastUpdated = 2,
                    read = listOf("r1"),
                    annotations = listOf(annotation("tx1", "legacy note", 2))
                )
            assertEquals(expected, written.captured)
            assertEquals(expected, result)
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(canonicalFile, any(), key) }
            verify(exactly = 1) { legacyFile.delete() }
            verify(exactly = 0) { canonicalFile.delete() }
        }

    @Test
    fun bookmarksResolveNewestWinsIncludingAnUnbookmarkTombstone() =
        runTest {
            val result =
                merge(
                    canonical =
                        metadata(
                            lastUpdated = 1,
                            bookmarked = listOf(bookmark("tx1", true, 1), bookmark("tx2", true, 5))
                        ),
                    legacy =
                        metadata(
                            lastUpdated = 2,
                            bookmarked = listOf(bookmark("tx1", false, 2), bookmark("tx2", false, 3))
                        )
                )

            assertEquals(
                listOf(bookmark("tx1", false, 2), bookmark("tx2", true, 5)),
                result.accountMetadata.bookmarked
            )
        }

    @Test
    fun notesResolveNewestWinsIncludingADeleteTombstoneWithoutConcatenating() =
        runTest {
            val result =
                merge(
                    canonical =
                        metadata(
                            lastUpdated = 1,
                            annotations = listOf(annotation("tx1", "deleted later", 1), annotation("tx2", "kept", 5))
                        ),
                    legacy =
                        metadata(
                            lastUpdated = 2,
                            annotations = listOf(annotation("tx1", null, 2), annotation("tx2", "stale", 3))
                        )
                )

            assertEquals(
                listOf(annotation("tx1", null, 2), annotation("tx2", "kept", 5)),
                result.accountMetadata.annotations
            )
        }

    @Test
    fun readEntriesAreUnioned() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, read = listOf("r1", "r2")),
                    legacy = metadata(lastUpdated = 2, read = listOf("r2", "r3"))
                )

            assertEquals(setOf("r1", "r2", "r3"), result.accountMetadata.read.toSet())
            assertEquals(3, result.accountMetadata.read.size)
        }

    @Test
    fun swapIdsResolveNewestWins() =
        runTest {
            val result =
                merge(
                    canonical =
                        metadata(
                            lastUpdated = 1,
                            swapIds = listOf(swap("s1", "canonical", 1), swap("s2", "canonical", 5))
                        ),
                    legacy =
                        metadata(
                            lastUpdated = 2,
                            swapIds = listOf(swap("s1", "legacy", 2), swap("s2", "legacy", 3))
                        )
                )

            assertEquals(
                listOf(swap("s1", "legacy", 2), swap("s2", "canonical", 5)),
                result.accountMetadata.swaps.swapIds
            )
        }

    @Test
    fun assetHistoryComesWholeFromTheNewerFileCappedAtTenInOrder() =
        runTest {
            val legacyHistory = (11 downTo 0).map { "token$it:chain" }.toSet()
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, history = setOf("old:chain", "token3:chain")),
                    legacy = metadata(lastUpdated = 2, history = legacyHistory)
                )

            assertEquals(legacyHistory.take(10), result.history())
        }

    @Test
    fun assetHistoryOfAnOlderLegacyFileIsDropped() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 2, history = setOf("a:chain", "b:chain")),
                    legacy = metadata(lastUpdated = 1, history = setOf("c:chain", "a:chain"))
                )

            assertEquals(listOf("a:chain", "b:chain"), result.history())
        }

    @Test
    fun tiesKeepTheCanonicalSide() =
        runTest {
            val result =
                merge(
                    canonical =
                        metadata(
                            lastUpdated = 3,
                            bookmarked = listOf(bookmark("tx1", true, 3)),
                            annotations = listOf(annotation("tx1", "canonical", 3)),
                            swapIds = listOf(swap("s1", "canonical", 3)),
                            history = setOf("canonical:chain")
                        ),
                    legacy =
                        metadata(
                            lastUpdated = 3,
                            bookmarked = listOf(bookmark("tx1", false, 3)),
                            annotations = listOf(annotation("tx1", "legacy", 3)),
                            swapIds = listOf(swap("s1", "legacy", 3)),
                            history = setOf("legacy:chain")
                        )
                )

            assertEquals(
                metadata(
                    lastUpdated = 3,
                    bookmarked = listOf(bookmark("tx1", true, 3)),
                    annotations = listOf(annotation("tx1", "canonical", 3)),
                    swapIds = listOf(swap("s1", "canonical", 3)),
                    history = setOf("canonical:chain")
                ),
                result
            )
        }

    @Test
    fun duplicateIdsWithinOneFileResolveNewestWins() =
        runTest {
            val result =
                merge(
                    canonical =
                        metadata(
                            lastUpdated = 1,
                            bookmarked = listOf(bookmark("tx1", true, 5), bookmark("tx1", false, 1)),
                            annotations = listOf(annotation("tx1", "newer", 5), annotation("tx1", "older", 1)),
                            swapIds = listOf(swap("s1", "newer", 5), swap("s1", "older", 1))
                        ),
                    legacy = metadata(lastUpdated = 2)
                )

            assertEquals(listOf(bookmark("tx1", true, 5)), result.accountMetadata.bookmarked)
            assertEquals(listOf(annotation("tx1", "newer", 5)), result.accountMetadata.annotations)
            assertEquals(listOf(swap("s1", "newer", 5)), result.accountMetadata.swaps.swapIds)
        }

    @Test
    fun theMergedTopLevelTimestampIsTheNewerOne() =
        runTest {
            val result = merge(canonical = metadata(lastUpdated = 7), legacy = metadata(lastUpdated = 4))

            assertEquals(Instant.ofEpochSecond(7), result.lastUpdated)
        }

    @Test
    fun aFailedMergeWriteDeletesNothing() =
        runTest {
            every { metadataProvider.writeMetadataToFile(any(), any(), any()) } throws IOException("disk full")

            val result =
                merge(canonical = metadata(lastUpdated = 1), legacy = metadata(lastUpdated = 2, read = listOf("r1")))

            assertEquals(metadata(lastUpdated = 2, read = listOf("r1")), result)
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(canonicalFile, any(), key) }
            verify(exactly = 0) { legacyFile.delete() }
            verify(exactly = 0) { canonicalFile.delete() }
        }

    @Test
    fun anUndecodableLegacyFileIsKeptAndDoesNotTriggerARewrite() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws DecryptionException()

            val result = observe()

            assertEquals(metadata(lastUpdated = 1), result)
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aLegacyFileThatLaterDecodesIsMergedThenDeleted() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws
                DecryptionException() andThen metadata(lastUpdated = 2, read = listOf("r1"))

            observe()
            verify(exactly = 0) { legacyFile.delete() }

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(canonicalFile, result, key) }
            verify(exactly = 1) { legacyFile.delete() }
        }

    @Test
    fun anUndecodableCanonicalFileIsSetAsideBeforeAnyWriteAndLaterMergedBack() =
        runTest {
            val setAsideFile = mockk<File>(relaxed = true)
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws DecryptionException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r2"))

            observe()

            verifyOrder {
                metadataStorageProvider.setAsideUndecodable(canonicalFile)
                metadataProvider.writeMetadataToFile(canonicalFile, any(), key)
            }
            verify(exactly = 0) { canonicalFile.delete() }
            verify(exactly = 1) { legacyFile.delete() }

            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, setAsideFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r2"))
            every { metadataProvider.readMetadataFromFile(setAsideFile, key) } returns
                metadata(lastUpdated = 1, read = listOf("r1"))

            val result = observe()

            assertEquals(setOf("r1", "r2"), result.accountMetadata.read.toSet())
            verify(exactly = 1) { setAsideFile.delete() }
        }

    @Test
    fun anUndecodableCanonicalFileThatCannotBeSetAsideIsNeverWrittenOver() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns false
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws DecryptionException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns metadata(lastUpdated = 2)

            val dataSource = dataSource()
            dataSource.observeContent(key).first { it != null }
            dataSource.markTxMemoAsRead("tx1", key)

            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aZeroByteCanonicalFileCountsAsAbsent() =
        runTest {
            every { metadataStorageProvider.sizeOf(canonicalFile) } returns 0L
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 0) { metadataProvider.readMetadataFromFile(canonicalFile, any()) }
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(canonicalFile, result, key) }
            verify(exactly = 1) { legacyFile.delete() }
        }

    @Test
    fun anIOExceptionIsRetriedUpToThreeAttempts() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws
                IOException() andThenThrows IOException() andThen metadata(lastUpdated = 1, read = listOf("r1"))

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 3) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
        }

    @Test
    fun aPersistentIOExceptionOnTheCanonicalFileIsNeitherSetAsideNorWrittenOver() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws IOException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))

            val dataSource = dataSource()
            val result = assertIs<MetadataObservation.Unavailable>(dataSource.observe(key).first { it != null })
            dataSource.markTxMemoAsRead("tx1", key)

            assertEquals(metadata(lastUpdated = 2, read = listOf("r1")), result.content)
            verify(exactly = 6) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aDecryptionFailureIsNotRetried() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws DecryptionException()

            observe()

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
        }

    @Test
    fun aListingFailureWritesNothing() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } throws IOException()
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns
                metadata(lastUpdated = 1, read = listOf("r1"))

            val dataSource = dataSource()
            val result = checkNotNull(dataSource.observeContent(key).first { it != null })
            dataSource.markTxMemoAsRead("tx2", key)

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { canonicalFile.delete() }
        }

    @Test
    fun aCanonicalFileThatCannotBeCreatedDoesNotEndTheObserveFlow() =
        runTest {
            every { metadataStorageProvider.getOrCreateStorageFile(key) } throws IOException()
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(legacyFile)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aSetAsideFileHoldingTheNewestEntryWinsAThreeFileMerge() =
        runTest {
            val setAsideFile = mockk<File>(relaxed = true)
            every { metadataStorageProvider.getStorageFiles(key) } returns
                listOf(canonicalFile, setAsideFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns
                metadata(lastUpdated = 1, annotations = listOf(annotation("tx1", "canonical", 1)))
            every { metadataProvider.readMetadataFromFile(setAsideFile, key) } returns
                metadata(lastUpdated = 3, annotations = listOf(annotation("tx1", "set aside", 3)))
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, annotations = listOf(annotation("tx1", "legacy", 2)))

            val result = observe()

            assertEquals(
                metadata(lastUpdated = 3, annotations = listOf(annotation("tx1", "set aside", 3))),
                result
            )
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(canonicalFile, result, key) }
            verify(exactly = 1) { setAsideFile.delete() }
            verify(exactly = 1) { legacyFile.delete() }
        }

    @Test
    fun aTieBetweenASetAsideAndALegacyFileKeepsTheFirstInListingOrder() =
        runTest {
            val setAsideFile = mockk<File>(relaxed = true)
            every { metadataStorageProvider.sizeOf(canonicalFile) } returns 0L
            every { metadataStorageProvider.getStorageFiles(key) } returns
                listOf(canonicalFile, setAsideFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(setAsideFile, key) } returns
                metadata(
                    lastUpdated = 2,
                    annotations = listOf(annotation("tx1", "set aside", 2)),
                    history = setOf("aside:chain")
                )
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(
                    lastUpdated = 2,
                    annotations = listOf(annotation("tx1", "legacy", 2)),
                    history = setOf("legacy:chain")
                )

            val result = observe()

            assertEquals(listOf(annotation("tx1", "set aside", 2)), result.accountMetadata.annotations)
            assertEquals(listOf("aside:chain"), result.history())
        }

    @Test
    fun updateSwapKeepsTheSwapEntryTimestamp() =
        runTest {
            val written = slot<MetadataV3>()
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns
                metadata(lastUpdated = 1, swapIds = listOf(swap("s1", "near", 5)))
            every { metadataProvider.writeMetadataToFile(canonicalFile, capture(written), key) } just Runs

            dataSource().updateSwap(
                depositAddress = "s1",
                amountOutFormatted = BigDecimal.TEN,
                status = SwapStatus.SUCCESS,
                mode = SwapMode.EXACT_INPUT,
                origin = swapAsset(),
                destination = swapAsset(),
                key = key
            )

            val updated =
                written.captured.accountMetadata.swaps.swapIds
                    .single()
            assertEquals(SwapStatus.SUCCESS, updated.status)
            assertEquals(Instant.ofEpochSecond(5), updated.lastUpdated)
        }

    @Test
    fun overlappingActivityAndDetailRefreshesKeepSettlementThroughObserverRestart() = runTest {
        val saved = AtomicReference(
            metadata(lastUpdated = 1, swapIds = listOf(swap("s1", "near", 5).copy(status = SwapStatus.PENDING)))
        )
        every { canonicalFile.name } returns key.fileIdentifier()
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers { saved.get() }
        every { metadataProvider.writeMetadataToFile(canonicalFile, any(), key) } answers {
            saved.set(secondArg())
        }
        val uuid = AccountUuid.new(ByteArray(16))
        val wallet = mockk<ZodlAccount> { every { sdkAccount } returns Account.new(uuid) }
        val accounts = mockk<AccountDataSource> {
            every { selectedAccount } returns MutableStateFlow<WalletAccount?>(wallet)
            every { allAccounts } returns MutableStateFlow<List<WalletAccount>?>(listOf(wallet))
            coEvery { getSelectedAccount() } returns wallet
        }
        val simpleAsset = swapAsset()
        val ownership = WalletWriteAccess()
        fun repository() = MetadataRepositoryImpl(
            accountDataSource = accounts,
            metadataDataSource = dataSource(),
            metadataKeyStorageProvider = mockk<MetadataKeyStorageProvider> { coEvery { get(uuid) } returns key },
            persistableWalletProvider = mockk(),
            simpleSwapAssetProvider = mockk<SimpleSwapAssetProvider> {
                every { get(any(), any()) } returns simpleAsset
            },
            walletWriteAccess = ownership
        )
        fun response(currentStatus: SwapStatus, output: BigDecimal) = mockk<SwapQuoteStatus> {
            every { status } returns currentStatus
            every { quotedAmountOut } returns BigDecimal.ONE
            every { executedAmountOut } returns output
            every { refundedFormatted } returns null
            every { mode } returns SwapMode.EXACT_INPUT
            every { originAsset } returns SwapCatalogTestFixture.nativeZec
            every { destinationAsset } returns SwapCatalogTestFixture.nativeZec
        }
        val entered = CompletableDeferred<Unit>()
        val releaseOldResponse = CompletableDeferred<Unit>()
        val detailLoading = CompletableDeferred<Unit>()
        var checks = 0
        val provider = mockk<SwapRepository> {
            coEvery { checkSwapStatus(any(), any()) } coAnswers {
                when (++checks) {
                    1 -> {
                        entered.complete(Unit)
                        releaseOldResponse.await()
                        response(SwapStatus.PROCESSING, BigDecimal.ONE)
                    }
                    2 -> response(SwapStatus.SUCCESS, BigDecimal.TEN)
                    else -> response(SwapStatus.PROCESSING, BigDecimal.ONE)
                }
            }
        }
        val checkStatus = GetSwapStatusUseCase(repository(), provider)
        val activity = async { checkStatus("s1") }
        runCurrent()
        assertTrue(entered.isCompleted, "The first exact metadata lookup must admit a request")
        val details = async {
            checkStatus.observe("s1").first {
                if (it.savedMetadata != null) detailLoading.complete(Unit)
                !it.isLoading
            }
        }
        runCurrent()
        assertTrue(detailLoading.isCompleted, "The detail must use the same durable record")
        coVerify(exactly = 1) { provider.checkSwapStatus(any(), any()) }

        releaseOldResponse.complete(Unit)
        val activityResult = activity.await()
        val detailResult = details.await()
        assertNull(activityResult.error)
        assertNull(detailResult.error)
        assertEquals(SwapStatus.PROCESSING, activityResult.status?.status)
        assertEquals(SwapStatus.SUCCESS, detailResult.status?.status)

        val restarted = GetSwapStatusUseCase(repository(), provider)("s1")
        assertIs<IllegalStateException>(restarted.error)
        assertEquals(SwapStatus.SUCCESS, restarted.savedMetadata?.status)
        assertEquals(BigDecimal.TEN, restarted.savedMetadata?.amountOutFormatted)
        assertEquals(SwapStatus.SUCCESS, saved.get().accountMetadata.swaps.swapIds.single().status)

        val metadata = repository()
        val beforeReset = checkNotNull(metadata.getSwapMetadata("s1"))
        ownership.beginReset()
        ownership.finishReset()
        ownership.replaceWallet {}
        assertNull(metadata.updateSwap(beforeReset, response(SwapStatus.SUCCESS, BigDecimal.ONE)))
        assertEquals(BigDecimal.TEN, saved.get().accountMetadata.swaps.swapIds.single().amountOutFormatted)
    }

    @Test
    fun aFailedUpdateWriteEmitsNothing() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            val dataSource = dataSource()
            val emitted = collectEmissions(dataSource)

            every { metadataProvider.writeMetadataToFile(any(), any(), any()) } throws IOException("disk full")
            dataSource.markTxMemoAsRead("failed", key)
            every { metadataProvider.writeMetadataToFile(any(), any(), any()) } just Runs
            dataSource.markTxMemoAsRead("after", key)
            runCurrent()

            assertEquals(listOf(emptyList(), listOf("after")), emitted.map { it.accountMetadata.read })
        }

    @Test
    fun aReadOnlyUpdateReportsItsAvailabilityWithoutAcknowledgingAnEdit() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            val dataSource = dataSource()
            val emitted = collectEmissions(dataSource)

            every { metadataStorageProvider.getStorageFiles(key) } throws IOException()
            assertFalse(dataSource.markTxMemoAsRead("failed", key))
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            assertTrue(dataSource.markTxMemoAsRead("after", key))
            runCurrent()

            // The middle emission is the incomplete read. It cannot claim the edit succeeded.
            assertEquals(listOf(emptyList(), emptyList(), listOf("after")), emitted.map { it.accountMetadata.read })
        }

    @Test
    fun emptyNonCanonicalAndSetAsideFilesAreDeletedWithoutARewrite() =
        runTest {
            val emptyLegacyFile = mockk<File>(relaxed = true)
            val emptySetAsideFile = mockk<File>(relaxed = true)
            every { metadataStorageProvider.sizeOf(emptyLegacyFile) } returns 0L
            every { metadataStorageProvider.sizeOf(emptySetAsideFile) } returns 0L
            every { metadataStorageProvider.getStorageFiles(key) } returns
                listOf(canonicalFile, emptySetAsideFile, emptyLegacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)

            val result = observe()

            assertEquals(metadata(lastUpdated = 1), result)
            verify(exactly = 1) { emptyLegacyFile.delete() }
            verify(exactly = 1) { emptySetAsideFile.delete() }
            verify(exactly = 0) { metadataProvider.readMetadataFromFile(emptyLegacyFile, any()) }
            verify(exactly = 0) { metadataProvider.readMetadataFromFile(emptySetAsideFile, any()) }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
        }

    @Test
    fun aFailedDirectoryFlushDeletesNothingAndSkipsTheMergedFilesForTheRestOfTheProcess() =
        runTest {
            val written = mergeWithFlush(isFlushFailing = { true })
            val dataSource = dataSource()

            val first = dataSource.observeContent(key).first { it != null }
            val second = dataSource.observeContent(key).first { it != null }

            assertEquals(written.captured, first)
            assertEquals(written.captured, second)
            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 2) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aNewProcessMergesAgainAndDeletesOnceTheFlushLands() =
        runTest {
            var isFlushFailing = true
            mergeWithFlush(isFlushFailing = { isFlushFailing })

            dataSource().observeContent(key).first { it != null }
            verify(exactly = 0) { legacyFile.delete() }

            isFlushFailing = false
            dataSource().observeContent(key).first { it != null }

            verify(exactly = 2) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 2) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 1) { legacyFile.delete() }
        }

    @Test
    fun aChangedLegacyFileIsMergedAgainAfterAFailedFlush() =
        runTest {
            mergeWithFlush(isFlushFailing = { true })
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            every { metadataStorageProvider.lastModifiedOf(legacyFile) } returns 2L
            dataSource.observeContent(key).first { it != null }
            every { metadataStorageProvider.sizeOf(legacyFile) } returns 2L
            dataSource.observeContent(key).first { it != null }

            verify(exactly = 3) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 3) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aCanonicalFileThatTurnsUndecodableBringsTheMergedFilesBack() =
        runTest {
            mergeWithFlush(isFlushFailing = { true })
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws DecryptionException()
            val result = dataSource.observeContent(key).first { it != null }

            assertEquals(listOf("r1"), result?.accountMetadata?.read)
            verify(exactly = 2) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun anUnreadableCanonicalFileBringsTheMergedFilesBackWithoutWriting() =
        runTest {
            mergeWithFlush(isFlushFailing = { true })
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws IOException()
            val result = dataSource.observeContent(key).first { it != null }

            assertEquals(listOf("r1"), result?.accountMetadata?.read)
            verify(exactly = 2) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 1) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aMergedLegacyFileIsMergedAgainWithADifferentKeyList() =
        runTest {
            val longerKey = metadataKey(0, 1, 2)
            every { metadataProvider.syncDirectoryOf(any()) } throws IOException("flush failed")
            every { metadataStorageProvider.getOrCreateStorageFile(longerKey) } returns canonicalFile
            every { metadataStorageProvider.getStorageFiles(any()) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, any()) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, any()) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            dataSource.observeContent(key).first { it != null }
            dataSource.observe(longerKey).first { it != null }

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, longerKey) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun anUnexpectedExceptionIsRetriedOnTheNextReadWhileADecryptionFailureIsSkipped() =
        runTest {
            val setAsideFile = mockk<File>(relaxed = true)
            every { setAsideFile.path } returns "set-aside"
            every { legacyFile.path } returns "legacy"
            every { metadataStorageProvider.getStorageFiles(key) } returns
                listOf(canonicalFile, setAsideFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(setAsideFile, key) } throws DecryptionException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws IllegalStateException()
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            dataSource.observeContent(key).first { it != null }

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(setAsideFile, key) }
            verify(exactly = 2) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 0) { legacyFile.delete() }
            verify(exactly = 0) { setAsideFile.delete() }
        }

    @Test
    fun aTruncatedHeaderIsSkippedLikeADecryptionFailure() =
        runTest {
            assertSkippedAfterOneRead(IllegalArgumentException("Input is too short"))
        }

    @Test
    fun anUnknownEncryptionVersionIsSkippedLikeADecryptionFailure() =
        runTest {
            assertSkippedAfterOneRead(UnknownEncryptionVersionException())
        }

    @Test
    fun anUnexpectedExceptionOnTheCanonicalFileMakesTheReadReadOnlyWithoutSettingItAside() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws IllegalStateException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun updatesReportWhetherTheChangeWasSaved() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            val dataSource = dataSource()

            assertTrue(dataSource.setTxBookmark("tx1", true, key))
            assertTrue(dataSource.createOrUpdateTxNote("tx1", "note", key))
            assertTrue(dataSource.deleteTxNote("tx1", key))
            assertTrue(dataSource.markTxMemoAsRead("tx1", key))

            every { metadataProvider.writeMetadataToFile(any(), any(), any()) } throws IOException("disk full")

            assertFalse(dataSource.setTxBookmark("tx1", false, key))
            assertFalse(dataSource.createOrUpdateTxNote("tx1", "note", key))
            assertFalse(dataSource.deleteTxNote("tx1", key))
            assertFalse(dataSource.markTxMemoAsRead("tx1", key))
            assertNull(
                dataSource.updateSwap(
                    depositAddress = "s1",
                    amountOutFormatted = BigDecimal.ONE,
                    status = SwapStatus.SUCCESS,
                    mode = SwapMode.EXACT_INPUT,
                    origin = swapAsset(),
                    destination = swapAsset(),
                    key = key
                )
            )
        }

    @Test
    fun theAppearanceWithTheNewerOwnTimestampWinsWhateverTheFileTimestamps() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 5, appearance = appearance(0xFFFF383C, lastUpdated = 3)),
                    legacy = metadata(lastUpdated = 1, appearance = appearance(0xFF0088FF, lastUpdated = 4))
                )

            assertEquals(appearance(0xFF0088FF, lastUpdated = 4), result.accountMetadata.appearance)
        }

    @Test
    fun aFileWithoutAnAppearanceNeverRemovesTheOther() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, appearance = appearance(0xFFFF383C, lastUpdated = 1)),
                    legacy = metadata(lastUpdated = 9)
                )

            assertEquals(appearance(0xFFFF383C, lastUpdated = 1), result.accountMetadata.appearance)
        }

    @Test
    fun anAppearanceTieKeepsTheCanonicalSide() =
        runTest {
            val result =
                merge(
                    canonical = metadata(lastUpdated = 1, appearance = appearance(0xFFFF383C, lastUpdated = 4)),
                    legacy = metadata(lastUpdated = 9, appearance = appearance(0xFF0088FF, lastUpdated = 4))
                )

            assertEquals(appearance(0xFFFF383C, lastUpdated = 4), result.accountMetadata.appearance)
        }

    @Test
    fun aBookmarkChangeKeepsTheStoredAppearance() =
        runTest {
            val written = storedWithAppearance()

            assertTrue(dataSource().setTxBookmark("tx1", true, key))

            assertEquals(STORED_APPEARANCE, written.captured.accountMetadata.appearance)
            assertEquals(
                listOf("tx1"),
                written.captured.accountMetadata.bookmarked
                    .filter { it.isBookmarked }
                    .map { it.txId }
            )
        }

    @Test
    fun aNoteEditKeepsTheStoredAppearance() =
        runTest {
            val written = storedWithAppearance()

            assertTrue(dataSource().createOrUpdateTxNote("tx1", "rent", key))

            assertEquals(STORED_APPEARANCE, written.captured.accountMetadata.appearance)
            assertEquals(
                listOf("rent"),
                written.captured.accountMetadata.annotations
                    .map { it.content }
            )
        }

    @Test
    fun setAccountColorWritesTheColor() =
        runTest {
            val written = slot<MetadataV3>()
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers {
                if (written.isCaptured) written.captured else metadata(lastUpdated = 1, read = listOf("r1"))
            }
            every {
                metadataProvider.writeMetadataToFileIfAllowed(canonicalFile, capture(written), key, any())
            } answers {
                arg<() -> Boolean>(3)()
            }
            val dataSource = dataSource()

            assertTrue(dataSource.setAccountColor(Color(0x80BE38F3), key))
            assertEquals(
                Color(0x80BE38F3),
                written.captured.accountMetadata.appearance
                    ?.color
            )
            assertEquals(listOf("r1"), written.captured.accountMetadata.read)
        }

    @Test
    fun colorEditLosingPermissionDuringTheReadDoesNotWrite() = runTest {
        var permitted = true
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers {
            permitted = false
            metadata(lastUpdated = 1L, read = listOf("r1"))
        }

        assertFalse(dataSource().setAccountColor(Color(0x80BE38F3), key) { permitted })
        verify(exactly = 0) { metadataProvider.writeMetadataToFileIfAllowed(any(), any(), any(), any()) }
    }

    @Test
    fun revokedColorEditDoesNotCreateACanonicalFileAfterListing() = runTest {
        var permitted = true
        every { metadataStorageProvider.getStorageFiles(key) } answers {
            permitted = false
            emptyList()
        }

        assertFalse(dataSource().setAccountColor(Color(0x80BE38F3), key) { permitted })
        verify(exactly = 0) { metadataStorageProvider.getStorageFile(any()) }
        verify(exactly = 0) { metadataStorageProvider.getOrCreateStorageFile(any()) }
    }

    @Test
    fun firstColorEditRevokedDuringPreparationLeavesNoMetadataFile() = runTest {
        val storageRoot = createTempDirectory("first-color-edit").toFile()
        try {
            val context = mockk<Context> { every { filesDir } returns storageRoot }
            val storage = MetadataStorageProviderImpl(context, directorySync = {})
            var permitted = true
            var revokeDuringEncryption = true
            val encryptor = mockk<MetadataEncryptor> {
                every { encrypt(any(), any(), any()) } answers {
                    secondArg<OutputStream>().write("synthetic".toByteArray())
                    if (revokeDuringEncryption) permitted = false
                }
                every { decrypt(any(), any()) } returns metadata(lastUpdated = 1)
            }
            val dataSource = dataSource(storage, MetadataProviderImpl(encryptor, directorySync = {}))
            val color = Color(0x80BE38F3)

            assertFalse(dataSource.setAccountColor(color, key) { permitted })
            assertFalse(permitted)
            assertEquals(emptyList(), storage.getStorageFile(key).parentFile?.list()?.toList())

            permitted = true
            revokeDuringEncryption = false
            assertTrue(dataSource.setAccountColor(color, key) { permitted })
            assertEquals("synthetic", storage.getStorageFile(key).readText())
        } finally {
            storageRoot.deleteRecursively()
        }
    }

    @Test
    fun revokedColorEditKeepsLegacyFilesUntouched() = runTest {
        var permitted = true
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
        every { metadataProvider.readMetadataFromFile(legacyFile, key) } answers {
            permitted = false
            metadata(lastUpdated = 2, read = listOf("legacy"))
        }

        assertFalse(dataSource().setAccountColor(Color(0x80BE38F3), key) { permitted })
        verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
        verify(exactly = 0) { metadataProvider.writeMetadataToFileIfAllowed(any(), any(), any(), any()) }
        verify(exactly = 0) { legacyFile.delete() }
    }

    /**
     * The import flow stores the colour just as the account appears and its observer starts: a
     * write that takes the lock the moment the initial read releases it, before the observer could
     * start collecting updates, must still reach the observer. The write starts during the initial
     * read and waits for the lock; the unconfined dispatchers run it to completion inside the read's
     * unlock, which is exactly that gap.
     */
    @Test
    fun aWriteRightAfterTheInitialReadIsStillObserved() =
        runTest {
            val written = slot<MetadataV3>()
            lateinit var dataSource: MetadataDataSourceImpl
            var isWriteStarted = false
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers {
                if (!isWriteStarted) {
                    isWriteStarted = true
                    backgroundScope.launch(Dispatchers.Unconfined) {
                        dataSource.setAccountColor(Color(0x80BE38F3), key)
                    }
                }
                if (written.isCaptured) written.captured else metadata(lastUpdated = 1)
            }
            every {
                metadataProvider.writeMetadataToFileIfAllowed(canonicalFile, capture(written), key, any())
            } answers {
                arg<() -> Boolean>(3)()
            }
            dataSource =
                MetadataDataSourceImpl(
                    metadataStorageProvider = metadataStorageProvider,
                    metadataProvider = metadataProvider,
                    simpleSwapAssetProvider = mockk<SimpleSwapAssetProvider>(),
                    ioDispatcher = Dispatchers.Unconfined
                )
            val colors = mutableListOf<Color?>()

            backgroundScope.launch {
                dataSource.observeContent(key).filterNotNull().collect { metadata ->
                    colors += metadata.accountMetadata.appearance?.color
                }
            }
            runCurrent()

            assertTrue(written.isCaptured)
            assertEquals(listOf(null, Color(0x80BE38F3)), colors)
        }

    @Test
    fun aReadOnlyUpdateReportsThatNothingWasSaved() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } throws IOException()
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)

            assertFalse(dataSource().createOrUpdateTxNote("tx1", "note", key))
        }

    @Test
    fun anUndecodableLegacyFileIsNotDecryptedAgainWhileNothingChanged() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws DecryptionException()
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            dataSource.observeContent(key).first { it != null }
            dataSource.markTxMemoAsRead("tx1", key)

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun anUndecodableLegacyFileIsTriedAgainOnceItChanges() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws DecryptionException()
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            every { metadataStorageProvider.lastModifiedOf(legacyFile) } returns 2L
            dataSource.observeContent(key).first { it != null }
            every { metadataStorageProvider.sizeOf(legacyFile) } returns 2L
            dataSource.observeContent(key).first { it != null }

            verify(exactly = 3) { metadataProvider.readMetadataFromFile(legacyFile, key) }
        }

    @Test
    fun anUndecodableLegacyFileIsTriedAgainWithADifferentKeyList() =
        runTest {
            val longerKey = metadataKey(0, 1, 2)
            every { metadataStorageProvider.getOrCreateStorageFile(longerKey) } returns canonicalFile
            every { metadataStorageProvider.getStorageFiles(any()) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, any()) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, any()) } throws DecryptionException()
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            dataSource.observe(longerKey).first { it != null }

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, key) }
            verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, longerKey) }
        }

    @Test
    fun anUndecodableLegacyFileIsTriedAgainInANewProcess() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws DecryptionException()

            dataSource().observeContent(key).first { it != null }
            dataSource().observeContent(key).first { it != null }

            verify(exactly = 2) { metadataProvider.readMetadataFromFile(legacyFile, key) }
        }

    @Test
    fun anUndecodableCanonicalFileIsNeverSkipped() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns false
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws DecryptionException()
            val dataSource = dataSource()

            dataSource.observeContent(key).first { it != null }
            dataSource.observeContent(key).first { it != null }

            verify(exactly = 2) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
        }

    @Test
    fun deleteRemovesEveryFileThroughTheStorageProvider() =
        runTest {
            every { metadataStorageProvider.deleteStorageFiles() } just Runs
            every { metadataStorageProvider.getStorageFiles(key) } throws IOException()

            dataSource().delete()

            verify(exactly = 1) { metadataStorageProvider.deleteStorageFiles() }
        }

    @Test
    fun emptyNonCanonicalFilesAreKeptOnAReadOnlyRead() =
        runTest {
            val emptyLegacyFile = mockk<File>(relaxed = true)
            every { metadataStorageProvider.sizeOf(emptyLegacyFile) } returns 0L
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, emptyLegacyFile)
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws IOException()

            observe()

            verify(exactly = 0) { emptyLegacyFile.delete() }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
        }

    @Test
    fun aMissingLegacyFileCountsAsAbsent() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.sizeOf(legacyFile) } throws NoSuchFileException("legacy")
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)

            val result = observe()

            assertEquals(metadata(lastUpdated = 1), result)
            verify(exactly = 1) { metadataStorageProvider.sizeOf(legacyFile) }
            verify(exactly = 0) { metadataProvider.readMetadataFromFile(legacyFile, any()) }
            verify(exactly = 0) { legacyFile.delete() }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
        }

    @Test
    fun aLegacyFileWhoseSizeCannotBeReadIsRetriedAndKept() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.sizeOf(legacyFile) } throws IOException()
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)

            observe()

            verify(exactly = 3) { metadataStorageProvider.sizeOf(legacyFile) }
            verify(exactly = 0) { metadataProvider.readMetadataFromFile(legacyFile, any()) }
            verify(exactly = 0) { legacyFile.delete() }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
        }

    @Test
    fun aCanonicalFileWhoseSizeCannotBeReadMakesTheReadReadOnly() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.sizeOf(canonicalFile) } throws IOException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
                metadata(lastUpdated = 2, read = listOf("r1"))

            val result = observe()

            assertEquals(listOf("r1"), result.accountMetadata.read)
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun anErrorWhileReadingIsRethrown() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws OutOfMemoryError()

            assertFailsWith<OutOfMemoryError> { observe() }
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
        }

    @Test
    fun anErrorWhileWritingIsRethrown() =
        runTest {
            every { metadataProvider.writeMetadataToFile(any(), any(), any()) } throws OutOfMemoryError()

            assertFailsWith<OutOfMemoryError> {
                merge(canonical = metadata(lastUpdated = 1), legacy = metadata(lastUpdated = 2))
            }
            verify(exactly = 0) { legacyFile.delete() }
        }

    @Test
    fun aSecurityExceptionMakesTheReadReadOnlyWithoutSettingTheFileAside() =
        runTest {
            every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
            every { metadataStorageProvider.setAsideUndecodable(canonicalFile) } returns true
            every { metadataProvider.readMetadataFromFile(canonicalFile, key) } throws SecurityException()
            every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns metadata(lastUpdated = 2)

            observe()

            verify(exactly = 1) { metadataProvider.readMetadataFromFile(canonicalFile, key) }
            verify(exactly = 0) { metadataStorageProvider.setAsideUndecodable(any()) }
            verify(exactly = 0) { metadataProvider.writeMetadataToFile(any(), any(), any()) }
            verify(exactly = 0) { legacyFile.delete() }
        }

    /**
     * A canonical and a legacy file that merge, a canonical file that reads back whatever was last
     * written to it, and a directory flush that fails while [isFlushFailing] says so.
     */
    private fun mergeWithFlush(isFlushFailing: () -> Boolean): CapturingSlot<MetadataV3> {
        val written = slot<MetadataV3>()
        every { metadataProvider.syncDirectoryOf(any()) } answers {
            if (isFlushFailing()) throw IOException("flush failed")
        }
        every { metadataProvider.writeMetadataToFile(canonicalFile, capture(written), key) } just Runs
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers {
            if (written.isCaptured) written.captured else metadata(lastUpdated = 1)
        }
        every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns
            metadata(lastUpdated = 2, read = listOf("r1"))
        return written
    }

    /**
     * A legacy file that fails with [error] is read once and then skipped on the next read of the
     * same data source, and is never deleted.
     */
    private suspend fun TestScope.assertSkippedAfterOneRead(error: Exception) {
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns metadata(lastUpdated = 1)
        every { metadataProvider.readMetadataFromFile(legacyFile, key) } throws error
        val dataSource = dataSource()

        dataSource.observeContent(key).first { it != null }
        dataSource.observeContent(key).first { it != null }

        verify(exactly = 1) { metadataProvider.readMetadataFromFile(legacyFile, key) }
        verify(exactly = 0) { legacyFile.delete() }
    }

    private suspend fun TestScope.observe(): MetadataV3 =
        checkNotNull(dataSource().observeContent(key).first { it != null })

    /**
     * Starts collecting [dataSource]'s non-null emissions and runs the collector until it waits for
     * updates, so every later update is either recorded or provably never emitted.
     */
    private fun TestScope.collectEmissions(dataSource: MetadataDataSourceImpl): List<MetadataV3> {
        val emitted = mutableListOf<MetadataV3>()
        backgroundScope.launch {
            dataSource.observeContent(key).filterNotNull().collect { emitted += it }
        }
        runCurrent()
        return emitted
    }

    private fun swapAsset() =
        mockk<SimpleSwapAsset> {
            every { tokenTicker } returns "zec"
            every { chainTicker } returns "zec"
        }

    private suspend fun TestScope.merge(canonical: MetadataV3, legacy: MetadataV3): MetadataV3 {
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile, legacyFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } returns canonical
        every { metadataProvider.readMetadataFromFile(legacyFile, key) } returns legacy
        return observe()
    }

    /**
     * One canonical file holding [STORED_APPEARANCE], read back as whatever was last written to it;
     * the returned slot holds that last write.
     */
    private fun storedWithAppearance(): CapturingSlot<MetadataV3> {
        val written = slot<MetadataV3>()
        every { metadataStorageProvider.getStorageFiles(key) } returns listOf(canonicalFile)
        every { metadataProvider.readMetadataFromFile(canonicalFile, key) } answers {
            if (written.isCaptured) written.captured else metadata(lastUpdated = 1, appearance = STORED_APPEARANCE)
        }
        every { metadataProvider.writeMetadataToFile(canonicalFile, capture(written), key) } just Runs
        return written
    }

    private fun MetadataV3.history() = accountMetadata.swaps.lastUsedAssetHistory.toList()

    private fun TestScope.dataSource(
        storage: MetadataStorageProvider = metadataStorageProvider,
        provider: MetadataProvider = metadataProvider,
    ) =
        MetadataDataSourceImpl(
            metadataStorageProvider = storage,
            metadataProvider = provider,
            simpleSwapAssetProvider = mockk<SimpleSwapAssetProvider>(),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

    private fun metadata(
        lastUpdated: Long,
        bookmarked: List<BookmarkMetadataV3> = emptyList(),
        read: List<String> = emptyList(),
        annotations: List<AnnotationMetadataV3> = emptyList(),
        swapIds: List<SwapMetadataV3> = emptyList(),
        history: Set<String> = emptySet(),
        appearance: AccountAppearanceMetadataV3? = null,
    ) = MetadataV3(
        lastUpdated = Instant.ofEpochSecond(lastUpdated),
        accountMetadata =
            AccountMetadataV3(
                bookmarked = bookmarked,
                read = read,
                annotations = annotations,
                swaps = SwapsMetadataV3(swapIds = swapIds, lastUsedAssetHistory = history),
                appearance = appearance
            )
    )

    private fun appearance(argb: Long, lastUpdated: Long) =
        AccountAppearanceMetadataV3(color = Color(argb), lastUpdated = Instant.ofEpochSecond(lastUpdated))

    private fun bookmark(txId: String, isBookmarked: Boolean, lastUpdated: Long) =
        BookmarkMetadataV3(txId = txId, lastUpdated = Instant.ofEpochSecond(lastUpdated), isBookmarked = isBookmarked)

    private fun annotation(txId: String, content: String?, lastUpdated: Long) =
        AnnotationMetadataV3(txId = txId, content = content, lastUpdated = Instant.ofEpochSecond(lastUpdated))

    private fun swap(depositAddress: String, provider: String, lastUpdated: Long) =
        SwapMetadataV3(
            depositAddress = depositAddress,
            provider = provider,
            totalFees = Zatoshi(0),
            totalUSDFeesInternal = BigDecimal.ZERO,
            lastUpdated = Instant.ofEpochSecond(lastUpdated),
            fromAsset = MetadataSimpleSwapAssetV3(token = "zec", chain = "zec"),
            toAsset = MetadataSimpleSwapAssetV3(token = "usdc", chain = "near"),
            exactInput = true,
            status = null,
            amountOutFormatted = null
        )

    private fun metadataKey(vararg seeds: Int) =
        MetadataKey(
            bytes =
                seeds.map { seed ->
                    SecretBytes.copyFrom(ByteArray(SEED_SIZE) { (it + seed).toByte() }, InsecureSecretKeyAccess.get())
                }
        )

    private companion object {
        const val SEED_SIZE = 32
        val STORED_APPEARANCE =
            AccountAppearanceMetadataV3(color = Color(0xFFBE38F3), lastUpdated = Instant.ofEpochSecond(2))
    }
}

internal fun MetadataDataSource.observeContent(key: MetadataKey) = observe(key).map { it?.content }
