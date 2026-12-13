@file:Suppress("TooManyFunctions") // Keep swap retention beside the storage merge that reapplies its bound.

package co.electriccoin.zcash.ui.common.datasource

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.metadata.AccountAppearanceMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AccountMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.AnnotationMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.BookmarkMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapsMetadataV3
import co.electriccoin.zcash.ui.common.model.near.NearSignedQuoteEvidence
import co.electriccoin.zcash.ui.common.provider.MetadataProvider
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProvider
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.serialization.UnknownEncryptionVersionException
import co.electriccoin.zcash.ui.common.serialization.metadata.DecryptionException
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.NoSuchFileException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

internal class MetadataReadUnavailableException : IOException("Metadata read incomplete")

sealed interface MetadataObservation {
    val content: MetadataV3

    data class Available(override val content: MetadataV3) : MetadataObservation
    data class Unavailable(override val content: MetadataV3) : MetadataObservation
}

/**
 * Every update returns whether persistence was acknowledged. A false result can mean read-only
 * storage or a write failure, including a failed acknowledgement after rename. Callers retain
 * their desired edit for an idempotent retry instead of assuming either persisted value.
 */
@Suppress("TooManyFunctions")
interface MetadataDataSource {
    fun observe(key: MetadataKey): Flow<MetadataObservation?>

    /** Publishes and returns canonical metadata after its directory sync. The caller owns wallet admission. */
    suspend fun read(key: MetadataKey): MetadataV3?

    suspend fun setTxBookmark(txId: String, isBookmarked: Boolean, key: MetadataKey): Boolean

    /** Reads the note only when this account's metadata can be edited. */
    suspend fun readTxNote(txId: String, key: MetadataKey): String?

    suspend fun createOrUpdateTxNote(
        txId: String,
        note: String,
        key: MetadataKey
    ): Boolean

    suspend fun deleteTxNote(txId: String, key: MetadataKey): Boolean

    suspend fun markTxMemoAsRead(txId: String, key: MetadataKey): Boolean

    suspend fun markTxAsSwap(
        depositAddress: String,
        provider: String,
        origin: SimpleSwapAsset,
        destination: SimpleSwapAsset,
        totalFees: Zatoshi,
        totalFeesUsd: BigDecimal,
        mode: SwapMode,
        amountOutFormatted: BigDecimal,
        status: SwapStatus,
        key: MetadataKey,
        reviewedIdentity: String? = null,
        signedQuoteEvidence: NearSignedQuoteEvidence? = null,
        reservationCreatedAt: Instant? = null,
    ): Boolean

    suspend fun updateSwap(
        depositAddress: String,
        amountOutFormatted: BigDecimal,
        status: SwapStatus,
        mode: SwapMode,
        origin: SimpleSwapAsset,
        destination: SimpleSwapAsset,
        key: MetadataKey,
        statusUpdatedAt: kotlin.time.Instant? = null,
        expectedCreatedAt: Instant? = null,
        expectedReviewedIdentity: String? = null,
        executedAmountOut: BigDecimal? = null,
        observedRefundAmount: BigDecimal? = null,
    ): SwapMetadataV3?

    suspend fun markSwapFundingNotSubmitted(
        depositAddress: String,
        expectedCreatedAt: Instant,
        expectedReviewedIdentity: String,
        key: MetadataKey,
    ): Boolean

    // suspend fun deleteSwap(depositAddress: String, key: MetadataKey)

    suspend fun addSwapAssetToHistory(
        tokenTicker: String,
        chainTicker: String,
        key: MetadataKey
    ): Boolean

    /** Stores [color] as the account's icon colour. */
    suspend fun setAccountColor(color: Color, key: MetadataKey, permits: () -> Boolean = { true }): Boolean

    suspend fun delete()
}

/**
 * Reads and writes an account's metadata files, merging every file of a key into the canonical
 * one. Merged files are deleted only after the write and the directory flush land; after a failed
 * flush they stay and are skipped for the rest of the process. Undecodable non-canonical and
 * set-aside files are skipped, not decrypted again, while their path, size, modification time and
 * the key list are unchanged, and retried in a new process. The canonical file is never skipped.
 */
@Suppress("TooManyFunctions")
class MetadataDataSourceImpl(
    private val metadataStorageProvider: MetadataStorageProvider,
    private val metadataProvider: MetadataProvider,
    private val simpleSwapAssetProvider: SimpleSwapAssetProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) : MetadataDataSource {
    private val mutex = Mutex()

    private val metadataUpdatePipeline = MutableSharedFlow<Pair<MetadataKey?, MetadataObservation?>>()

    /**
     * Non-canonical and set-aside files that failed to decode, remembered for the process lifetime:
     * they are skipped, not decrypted again, while their path, size, modification time and the
     * key's file identifiers are unchanged, and retried once any of these changes or in a new
     * process. Such a file is never deleted by a read; deleting the account's metadata still
     * removes it. The canonical file is never skipped.
     */
    private val undecodableFiles = ConcurrentHashMap.newKeySet<FileSignature>()

    /**
     * Non-canonical and set-aside files already merged into the canonical file whose directory
     * flush failed, remembered for the process lifetime on the same terms as [undecodableFiles].
     * They stay on disk and are skipped for the rest of the process, so a read neither merges nor
     * writes them again; a new process merges them again, which is idempotent, and deletes them
     * once the flush lands.
     */
    private val mergedFiles = ConcurrentHashMap.newKeySet<FileSignature>()

    private val isFlushFailureLogged = AtomicBoolean(false)

    override suspend fun read(key: MetadataKey): MetadataV3? =
        mutex.withLock {
            withContext(ioDispatcher) {
                val snapshot = readMetadata(key)
                val content = snapshot.metadata
                if (!snapshot.isComplete) unavailableRead(key, content)
                val canonicalName = key.fileIdentifier()
                val canonicalFile = runCatchingRecoverable { metadataStorageProvider.getStorageFiles(key) }
                    .getOrElse { unavailableRead(key, content) }
                    .firstOrNull { it.name == canonicalName }
                // Recovery can leave a merged snapshot in memory after a failed replacement.
                val canonical = canonicalFile?.let { readWithRetry(it, key, skipCacheFingerprint = null) }
                when (canonical) {
                    is FileRead.Decoded -> canonical.metadata.also { metadata ->
                        if (metadata != content) unavailableRead(key, content)
                        runCatchingRecoverable { metadataProvider.syncDirectoryOf(checkNotNull(canonicalFile)) }
                            .getOrElse { unavailableRead(key, content) }
                        metadataUpdatePipeline.emit(key to MetadataObservation.Available(metadata))
                    }
                    null, FileRead.Absent, FileRead.Empty -> {
                        if (content.accountMetadata != defaultAccountMetadata()) unavailableRead(key, content)
                        null
                    }
                    else -> unavailableRead(key, content)
                }
            }
        }

    /**
     * Null, then the file content, then every later update for [key]. The updates are subscribed to
     * under the same [mutex] as the read, and every update is published under it, so none is lost
     * or replayed between the two.
     */
    override fun observe(key: MetadataKey): Flow<MetadataObservation?> {
        val token = walletWriteAccess.token()
        return channelFlow {
            val updates = Channel<MetadataObservation?>(Channel.UNLIMITED)
            send(null)
            val initial =
                walletWriteAccess.write(token) {
                    mutex.withLock {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            metadataUpdatePipeline.collect { (k, m) ->
                                if (k == null || k.isSameAs(key)) {
                                    updates.send(m)
                                }
                            }
                        }
                        readMetadata(key).observe()
                    }
                }
            send(initial)
            for (update in updates) send(update)
        }.distinctUntilChanged()
    }

    override suspend fun setTxBookmark(txId: String, isBookmarked: Boolean, key: MetadataKey) =
        mutex.withLock {
            updateMetadataBookmark(txId = txId, key = key) {
                it.copy(
                    isBookmarked = isBookmarked,
                    lastUpdated = Instant.now(),
                )
            }
        }

    override suspend fun readTxNote(txId: String, key: MetadataKey): String? =
        mutex.withLock {
            val read = readMetadata(key)
            if (!read.isComplete) unavailableRead(key, read.metadata)
            read.metadata.accountMetadata.annotations.find { it.txId == txId }?.content
        }

    override suspend fun createOrUpdateTxNote(txId: String, note: String, key: MetadataKey) =
        mutex.withLock {
            updateMetadataAnnotation(
                txId = txId,
                key = key
            ) {
                it.copy(
                    content = note,
                    lastUpdated = Instant.now(),
                )
            }
        }

    override suspend fun deleteTxNote(txId: String, key: MetadataKey) =
        mutex.withLock {
            updateMetadataAnnotation(
                txId = txId,
                key = key
            ) {
                it.copy(
                    content = null,
                    lastUpdated = Instant.now(),
                )
            }
        }

    override suspend fun markTxMemoAsRead(txId: String, key: MetadataKey) =
        mutex.withLock {
            updateMetadata(
                key = key,
                transform = { metadata ->
                    metadata.copy(
                        read = (metadata.read.toSet() + txId).toList()
                    )
                }
            )
        }

    override suspend fun markTxAsSwap(
        depositAddress: String,
        provider: String,
        origin: SimpleSwapAsset,
        destination: SimpleSwapAsset,
        totalFees: Zatoshi,
        totalFeesUsd: BigDecimal,
        mode: SwapMode,
        amountOutFormatted: BigDecimal,
        status: SwapStatus,
        key: MetadataKey,
        reviewedIdentity: String?,
        signedQuoteEvidence: NearSignedQuoteEvidence?,
        reservationCreatedAt: Instant?,
    ) = mutex.withLock {
        updateMetadata(
            key = key,
            transform = { metadata ->
                val tracked = metadata.swaps.swapIds.firstOrNull { it.depositAddress == depositAddress }
                if (tracked != null && reservationCreatedAt != null) return@updateMetadata null
                if (tracked != null && (tracked.reviewedIdentity != null || reviewedIdentity != null)) {
                    // Re-acknowledge the same quote durably without replacing the saved settlement.
                    return@updateMetadata metadata.takeIf { tracked.reviewedIdentity == reviewedIdentity }
                }
                val evidence = signedQuoteEvidence.takeIf { reviewedIdentity != null }
                metadata.copy(
                    swaps =
                        metadata.swaps.copy(
                            swapIds =
                                metadata.swaps.swapIds
                                    .replaceOrAdd(predicate = { it.depositAddress == depositAddress }) {
                                        SwapMetadataV3(
                                            depositAddress = depositAddress,
                                            lastUpdated = reservationCreatedAt ?: Instant.now(),
                                            totalFees = totalFees,
                                            totalUSDFeesInternal = totalFeesUsd,
                                            provider = provider,
                                            fromAsset =
                                                MetadataSimpleSwapAssetV3(
                                                    token = origin.tokenTicker,
                                                    chain = origin.chainTicker
                                                ),
                                            toAsset =
                                                MetadataSimpleSwapAssetV3(
                                                    token = destination.tokenTicker,
                                                    chain = destination.chainTicker
                                                ),
                                            exactInput = mode == EXACT_INPUT,
                                            status = status,
                                            amountOutFormatted = amountOutFormatted,
                                            quotedAmountOut = amountOutFormatted,
                                            reviewedIdentity = reviewedIdentity,
                                            signedQuoteEvidence = evidence,
                                        )
                                    }.withBoundedQuoteEvidence()
                        ),
                )
            }
        )
    }

    override suspend fun updateSwap(
        depositAddress: String,
        amountOutFormatted: BigDecimal,
        status: SwapStatus,
        mode: SwapMode,
        origin: SimpleSwapAsset,
        destination: SimpleSwapAsset,
        key: MetadataKey,
        statusUpdatedAt: kotlin.time.Instant?,
        expectedCreatedAt: Instant?,
        expectedReviewedIdentity: String?,
        executedAmountOut: BigDecimal?,
        observedRefundAmount: BigDecimal?,
    ): SwapMetadataV3? =
        mutex.withLock {
            var savedSwap: SwapMetadataV3? = null
            val written = updateMetadata(
                key = key,
                transform = { metadata ->
                    val current = metadata.swaps.swapIds.firstOrNull { it.depositAddress == depositAddress }
                        ?: return@updateMetadata null
                    val sameEntry = expectedCreatedAt == null ||
                        (current.lastUpdated.toEpochMilli() == expectedCreatedAt.toEpochMilli() &&
                            current.reviewedIdentity == expectedReviewedIdentity)
                    if (!sameEntry ||
                        !current.acceptsStatus(status, statusUpdatedAt, executedAmountOut, observedRefundAmount)
                    ) {
                        return@updateMetadata null
                    }
                    val keepLegacy = status == SwapStatus.SUCCESS &&
                        current.legacySuccessfulOutput != null && executedAmountOut == null
                    val retainedExecution = current.executedAmountOut.takeIf {
                        status.canRetainExecutionFrom(current.status)
                    }
                    val mergedOutput = if (keepLegacy) {
                        current
                    } else {
                        current.withOutput(
                            quoted = current.quotedAmountOut ?: amountOutFormatted,
                            executed = executedAmountOut ?: retainedExecution,
                        )
                    }
                    val updated = mergedOutput.copy(
                        status = status,
                        observedRefundAmount = observedRefundAmount ?: current.observedRefundAmount,
                        statusUpdatedAt = statusUpdatedAt,
                        exactInput = if (current.reviewedIdentity == null) mode == EXACT_INPUT else current.exactInput,
                        fromAsset = MetadataSimpleSwapAssetV3(token = origin.tokenTicker, chain = origin.chainTicker),
                        toAsset = MetadataSimpleSwapAssetV3(
                            token = destination.tokenTicker, chain = destination.chainTicker
                        ),
                    )
                    savedSwap = updated
                    metadata.copy(
                        swaps =
                            metadata.swaps.copy(
                                swapIds =
                                    metadata.swaps.swapIds
                                        .update(predicate = { it.depositAddress == depositAddress }) { updated }
                            ),
                    )
                }
            )
            savedSwap.takeIf { written }
        }

    override suspend fun markSwapFundingNotSubmitted(
        depositAddress: String,
        expectedCreatedAt: Instant,
        expectedReviewedIdentity: String,
        key: MetadataKey,
    ): Boolean = mutex.withLock {
        updateMetadata(key = key, transform = { metadata ->
            val current = metadata.swaps.swapIds.firstOrNull { it.depositAddress == depositAddress }
                ?: return@updateMetadata null
            if (current.lastUpdated.toEpochMilli() != expectedCreatedAt.toEpochMilli() ||
                current.reviewedIdentity != expectedReviewedIdentity || current.status != SwapStatus.PENDING
            ) {
                return@updateMetadata null
            }
            metadata.copy(swaps = metadata.swaps.copy(swapIds = metadata.swaps.swapIds
                .update(predicate = { it.depositAddress == depositAddress }) { it.copy(fundingNotSubmitted = true) }))
        })
    }

    // override suspend fun deleteSwap(depositAddress: String, key: MetadataKey) {
    //     updateMetadata(
    //         key = key,
    //         transform = { metadata ->
    //             metadata.copy(
    //                 swaps =
    //                     metadata.swaps.copy(
    //                         swapIds =
    //                             metadata.swaps.swapIds
    //                                 .toMutableList()
    //                                 .apply {
    //                                     removeIf { it.depositAddress == depositAddress }
    //                                 }.toList()
    //                     ),
    //             )
    //         }
    //     )
    // }

    override suspend fun addSwapAssetToHistory(
        tokenTicker: String,
        chainTicker: String,
        key: MetadataKey
    ) = mutex.withLock {
        prependSwapAssetToHistory(
            tokenTicker = tokenTicker,
            chainTicker = chainTicker,
            key = key
        )
    }

    override suspend fun setAccountColor(color: Color, key: MetadataKey, permits: () -> Boolean) =
        mutex.withLock {
            if (!permits()) return@withLock false
            updateMetadata(key, beforeReplace = permits) { metadata ->
                if (!permits()) null else {
                    metadata.copy(appearance = AccountAppearanceMetadataV3(color = color, lastUpdated = Instant.now()))
                }
            }
        }

    override suspend fun delete() =
        withContext(ioDispatcher) {
            mutex.withLock {
                metadataStorageProvider.deleteStorageFiles()
                undecodableFiles.clear()
                mergedFiles.clear()
                metadataUpdatePipeline.emit(null to null)
            }
        }

    /**
     * A hardware-wallet account's metadata key can have more than one file on disk: the SDK
     * derives one key per viewing-key item, and a key read back in a different order than it was
     * derived in names a different file. This reads every file that exists under any of [key]'s
     * identifiers, merges the ones that decode into one [MetadataV3] and writes the result to the
     * canonical file. The merged files are deleted only after both the write and the directory
     * flush land; after a failed flush they stay on disk and are skipped for the rest of the
     * process, see [mergedFiles].
     *
     * An empty file carries no data: an empty canonical file counts as absent, and any other empty
     * file is deleted once the read is known to be writable. A file whose size or content cannot be
     * read, or that does not decode, is never deleted. An undecodable non-canonical or set-aside
     * file is skipped, not decrypted again, while its path, size, modification time and the key
     * list are unchanged, and retried in a new process, see [undecodableFiles]. The canonical file
     * is never skipped; one that does not decode is first set aside under a name
     * [MetadataStorageProvider.getStorageFiles] keeps finding, so nothing is written over it.
     *
     * The result is read-only, and nothing with data is written and nothing is deleted, when the
     * files cannot be listed, the canonical file cannot be created, the canonical file does not
     * decode and cannot be set aside, or the canonical file is unreadable: a [SecurityException] or
     * an unexpected exception on the first attempt, or another [IOException] after every retry. A
     * missing canonical file may be created empty by an unscoped read. Scoped edits resolve its
     * path and create the canonical file only when their guarded replacement commits.
     */
    private suspend fun readMetadata(key: MetadataKey, permits: (() -> Boolean)? = null): MetadataRead =
        withContext(ioDispatcher) {
            val existingFiles =
                runCatchingRecoverable { metadataStorageProvider.getStorageFiles(key) }
                    .onFailure { e -> Twig.warn { "Failed to list metadata files (${e.javaClass.simpleName})" } }
                    .getOrNull()
            val canonicalFile =
                runCatchingRecoverable {
                    metadataWriteTarget(key, permits)
                }.onFailure { e -> Twig.warn { "Failed to resolve metadata file (${e.javaClass.simpleName})" } }
                    .getOrNull()

            if (existingFiles == null || canonicalFile == null) {
                return@withContext readOnly(existingFiles ?: listOfNotNull(canonicalFile), key)
            }

            val canonicalRead = readWithRetry(canonicalFile, key, skipCacheFingerprint = null)
            if (canonicalRead == FileRead.Unreadable || canonicalRead == FileRead.Undecodable) {
                forgetMergedFiles(key)
            }
            val others = existingFiles.filterNot { it == canonicalFile }
            val keyFingerprint = if (others.isEmpty()) null else key.fingerprint()
            val otherReads = others.map { file -> file to readWithRetry(file, key, keyFingerprint) }
            val decodedOthers =
                otherReads.mapNotNull { (file, read) -> (read as? FileRead.Decoded)?.let { file to it } }

            if (!setAsideIfUndecodable(canonicalRead, canonicalFile, permits)) {
                return@withContext MetadataRead(
                    metadata = decodedOthers.map { it.second.metadata }.mergeOrDefault(),
                    isComplete = false
                )
            }

            otherReads.filter { (_, read) -> read == FileRead.Empty }.forEach { (file, _) ->
                deleteLogged(file, permits)
            }

            val canonicalMetadata = canonicalRead.decoded()
            // Quarantine preserves potentially recoverable history. It cannot establish absence.
            val complete = canonicalRead.hasKnownContents && otherReads.all { (_, read) -> read.hasKnownContents }
            if (decodedOthers.isEmpty()) {
                return@withContext MetadataRead(
                    metadata = canonicalMetadata ?: defaultMetadata(),
                    isComplete = complete
                )
            }

            val merged =
                (listOfNotNull(canonicalMetadata) + decodedOthers.map { it.second.metadata }).mergeOrDefault()
            if (writeToLocalStorage(merged, key, permits)) {
                retireMergedFiles(canonicalFile, decodedOthers, permits)
            }
            MetadataRead(metadata = merged, isComplete = complete)
        }

    /**
     * Deletes the files merged into [canonicalFile] once the directory flush lands; after a failed
     * flush keeps them and remembers them in [mergedFiles] for the rest of the process.
     */
    private fun retireMergedFiles(
        canonicalFile: File,
        merged: List<Pair<File, FileRead.Decoded>>,
        permits: (() -> Boolean)?,
    ) {
        if (syncDirectoryOf(canonicalFile)) {
            merged.forEach { (file, _) -> deleteLogged(file, permits) }
        } else {
            merged.forEach { (_, read) -> read.signature?.let { mergedFiles += it } }
        }
    }

    /**
     * Forgets the files remembered in [mergedFiles] for [key]'s identifiers, because the canonical
     * file they were merged into cannot be used in this read; they are then decoded again, and
     * deleted only if a later write and directory flush land.
     */
    private fun forgetMergedFiles(key: MetadataKey) {
        if (mergedFiles.isEmpty()) return
        val keyFingerprint = key.fingerprint()
        mergedFiles.removeIf { it.keyFingerprint == keyFingerprint }
    }

    private suspend fun readOnly(files: List<File>, key: MetadataKey): MetadataRead {
        val identifiers = key.fileIdentifiers()
        val canonicalName = identifiers.first()
        val keyFingerprint = if (files.all { it.name == canonicalName }) null else fingerprintOf(identifiers)
        return MetadataRead(
            metadata =
                files
                    .mapNotNull { file ->
                        val fingerprint = keyFingerprint.takeIf { file.name != canonicalName }
                        readWithRetry(file, key, fingerprint).decoded()
                    }.mergeOrDefault(),
            isComplete = false
        )
    }

    /**
     * Sets [canonicalFile] aside when [read] found it undecodable, and returns whether the canonical
     * name may now be written: true for a decoded, absent or empty file and for one set aside,
     * false for an unreadable file or a failed set-aside. [FileRead.AlreadyMerged] never comes from
     * the canonical file, which is never skipped, and only completes the match.
     */
    private fun setAsideIfUndecodable(
        read: FileRead,
        canonicalFile: File,
        permits: (() -> Boolean)?,
    ): Boolean =
        when (read) {
            is FileRead.Decoded, FileRead.Absent, FileRead.Empty, FileRead.AlreadyMerged -> true
            FileRead.Undecodable -> permits?.invoke() != false && setAsideUndecodable(canonicalFile)
            FileRead.Unreadable -> false
        }

    private fun setAsideUndecodable(file: File): Boolean =
        runCatchingRecoverable { check(metadataStorageProvider.setAsideUndecodable(file)) { "Rename failed" } }
            .onFailure { e -> Twig.warn { "Failed to set undecodable metadata aside (${e.javaClass.simpleName})" } }
            .isSuccess

    private fun syncDirectoryOf(file: File): Boolean =
        runCatchingRecoverable { metadataProvider.syncDirectoryOf(file) }
            .onFailure { e ->
                if (isFlushFailureLogged.compareAndSet(false, true)) {
                    Twig.warn { "Failed to flush the metadata directory (${e.javaClass.simpleName})" }
                }
            }.isSuccess

    private fun deleteLogged(file: File, permits: (() -> Boolean)? = null) {
        if (permits?.invoke() == false) return
        if (!file.delete() && file.exists()) {
            Twig.warn { "Failed to delete a metadata file" }
        }
    }

    /**
     * Reads [file] up to [READ_ATTEMPTS] attempts in total, retrying only an [IOException] other
     * than [NoSuchFileException]; see [readOnce] for how each failure is classified. A non-null
     * [skipCacheFingerprint] lets [undecodableFiles] and [mergedFiles] skip a file.
     */
    private suspend fun readWithRetry(file: File, key: MetadataKey, skipCacheFingerprint: String?): FileRead {
        var attempt = 1
        var read = readOnce(file, key, skipCacheFingerprint, isLastAttempt = attempt >= READ_ATTEMPTS)
        while (read == null) {
            attempt++
            delay(READ_RETRY_DELAY)
            read = readOnce(file, key, skipCacheFingerprint, isLastAttempt = attempt >= READ_ATTEMPTS)
        }
        return read
    }

    /**
     * One read of [file], sized first so an empty file is never decoded. A [NoSuchFileException]
     * is [FileRead.Absent] at once, a [SecurityException] is [FileRead.Unreadable] at once, any
     * other [IOException] returns null to ask for another attempt and is [FileRead.Unreadable] on
     * the last one; see [classifyReadFailure] for the rest. An [Error] or a
     * [kotlinx.coroutines.CancellationException] is rethrown. A file found in [undecodableFiles] is
     * [FileRead.Undecodable] and one found in [mergedFiles] is [FileRead.AlreadyMerged], neither
     * decrypted nor logged again.
     */
    private fun readOnce(
        file: File,
        key: MetadataKey,
        skipCacheFingerprint: String?,
        isLastAttempt: Boolean
    ): FileRead? {
        var signature: FileSignature? = null
        val result =
            runCatchingRecoverable {
                val size = metadataStorageProvider.sizeOf(file)
                signature =
                    skipCacheFingerprint?.let { fingerprint ->
                        FileSignature(file.path, size, metadataStorageProvider.lastModifiedOf(file), fingerprint)
                    }
                when {
                    size == 0L -> FileRead.Empty
                    signature?.let { it in undecodableFiles } == true -> FileRead.Undecodable
                    signature?.let { it in mergedFiles } == true -> FileRead.AlreadyMerged
                    else -> FileRead.Decoded(metadataProvider.readMetadataFromFile(file, key), signature)
                }
            }
        val error = result.exceptionOrNull() ?: return result.getOrThrow()
        val read = classifyReadFailure(error, isLastAttempt)
        if (read == FileRead.Undecodable) {
            signature?.let { undecodableFiles += it }
        }
        if (read == FileRead.Unreadable || read == FileRead.Undecodable) {
            Twig.warn { "Failed to read metadata (${error.javaClass.simpleName})" }
        }
        return read
    }

    /**
     * The key's file identifiers in order, derived from the key on each call, so the caches tell
     * key lists apart and never hold key bytes.
     */
    private fun MetadataKey.fingerprint(): String = fingerprintOf(fileIdentifiers())

    private fun fingerprintOf(identifiers: List<String>): String = identifiers.joinToString(separator = ",")

    /**
     * Only a genuine decode failure is [FileRead.Undecodable]: a [DecryptionException], an
     * [UnknownEncryptionVersionException], or the [IllegalArgumentException] of a truncated header.
     * Serialization errors never get here, because the encryptor turns them into a
     * [DecryptionException]. Any other exception is [FileRead.Unreadable], so it is never cached and
     * the file is read again next time.
     */
    private fun classifyReadFailure(error: Throwable, isLastAttempt: Boolean): FileRead? =
        when (error) {
            is NoSuchFileException -> FileRead.Absent
            is SecurityException -> FileRead.Unreadable
            is IOException -> if (isLastAttempt) FileRead.Unreadable else null
            is DecryptionException -> FileRead.Undecodable
            is UnknownEncryptionVersionException -> FileRead.Undecodable
            is IllegalArgumentException -> FileRead.Undecodable
            else -> FileRead.Unreadable
        }

    /**
     * Returns whether replacement and directory sync completed. A failed sync keeps any replacement
     * already renamed into place so tracking remains available for recovery.
     */
    private suspend fun writeToLocalStorage(
        metadata: MetadataV3,
        key: MetadataKey,
        beforeReplace: (() -> Boolean)? = null,
    ): Boolean = withContext(ioDispatcher) {
        runCatchingRecoverable {
            val file = metadataWriteTarget(key, beforeReplace) ?: return@runCatchingRecoverable false
            if (beforeReplace == null) {
                metadataProvider.writeMetadataToFile(file, metadata, key)
                true
            } else {
                metadataProvider.writeMetadataToFileIfAllowed(file, metadata, key, beforeReplace)
            }
        }.onFailure { e -> Twig.warn { "Failed to write metadata (${e.javaClass.simpleName})" } }
            .getOrDefault(false)
    }

    private fun metadataWriteTarget(key: MetadataKey, permits: (() -> Boolean)?): File? {
        if (permits?.invoke() == false) return null
        return if (permits == null) {
            metadataStorageProvider.getOrCreateStorageFile(key)
        } else {
            metadataStorageProvider.getStorageFile(key)
        }
    }

    private suspend fun updateMetadataAnnotation(
        txId: String,
        key: MetadataKey,
        transform: (AnnotationMetadataV3) -> AnnotationMetadataV3
    ) = updateMetadata(
        key = key,
        transform = { metadata ->
            metadata.copy(
                annotations =
                    metadata.annotations
                        .replaceOrAdd(
                            predicate = { it.txId == txId },
                            transform = {
                                val bookmarkMetadata = it ?: defaultAnnotationMetadata(txId)
                                transform(bookmarkMetadata)
                            }
                        )
            )
        }
    )

    private suspend fun updateMetadataBookmark(
        txId: String,
        key: MetadataKey,
        transform: (BookmarkMetadataV3) -> BookmarkMetadataV3
    ) = updateMetadata(
        key = key,
        transform = { metadata ->
            metadata.copy(
                bookmarked =
                    metadata.bookmarked
                        .replaceOrAdd(
                            predicate = { it.txId == txId },
                            transform = {
                                val bookmarkMetadata = it ?: defaultBookmarkMetadata(txId)
                                transform(bookmarkMetadata)
                            }
                        )
            )
        }
    )

    private suspend fun prependSwapAssetToHistory(
        tokenTicker: String,
        chainTicker: String,
        key: MetadataKey
    ) = updateMetadata(key) { metadata ->
        val current = metadata.swaps.lastUsedAssetHistory.toSimpleAssetSet()
        val newAsset = simpleSwapAssetProvider.get(tokenTicker = tokenTicker, chainTicker = chainTicker)

        val newList = current.toMutableList()
        if (newList.contains(newAsset)) newList.remove(newAsset)
        newList.add(0, newAsset)
        val finalSet =
            newList
                .take(MAX_SWAP_ASSETS_IN_HISTORY)
                .map { asset -> "${asset.tokenTicker}:${asset.chainTicker}" }
                .toSet()

        metadata.copy(
            swaps =
                metadata.swaps.copy(
                    lastUsedAssetHistory = finalSet
                )
        )
    }

    private suspend fun updateMetadata(
        key: MetadataKey,
        beforeReplace: (() -> Boolean)? = null,
        transform: (AccountMetadataV3) -> AccountMetadataV3?
    ): Boolean =
        withContext(ioDispatcher) {
            val read = readMetadata(key, beforeReplace)
            val authorized = beforeReplace?.invoke() != false
            if (!read.isComplete || !authorized) {
                if (authorized) {
                    metadataUpdatePipeline.emit(key to read.observe())
                    Twig.error { "Skipping the metadata update, the complete metadata is unavailable" }
                }
                return@withContext false
            }
            val metadata = read.metadata

            val accountMetadata = transform(metadata.accountMetadata) ?: return@withContext false

            val updatedMetadata =
                metadata.copy(
                    lastUpdated = Instant.now(),
                    accountMetadata = accountMetadata
                )

            val isWritten = writeToLocalStorage(updatedMetadata, key, beforeReplace)
            if (isWritten) {
                metadataUpdatePipeline.emit(key to MetadataObservation.Available(updatedMetadata))
            } else {
                Twig.error { "Skipping the metadata update, the write failed" }
            }
            isWritten
        }

    private suspend fun unavailableRead(key: MetadataKey, content: MetadataV3): Nothing {
        metadataUpdatePipeline.emit(key to MetadataObservation.Unavailable(content))
        throw MetadataReadUnavailableException()
    }

    private fun MetadataKey.isSameAs(other: MetadataKey): Boolean =
        bytes.size == other.bytes.size &&
            bytes.indices.all { index -> bytes[index].equalsSecretBytes(other.bytes[index]) }

    private fun List<MetadataV3>.mergeOrDefault(): MetadataV3 =
        if (isEmpty()) defaultMetadata() else reduce { merged, next -> merged.merge(next) }

    private fun defaultMetadata() =
        MetadataV3(
            lastUpdated = Instant.now(),
            accountMetadata = defaultAccountMetadata(),
        )

    private fun Set<String>.toSimpleAssetSet() =
        this
            .map {
                val data = it.split(":")
                simpleSwapAssetProvider.get(data[0], data[1])
            }.toSet()
}

/**
 * A file as [MetadataDataSourceImpl]'s process-lifetime caches remember it: its path, size and
 * modification time, and the file identifiers of the key it was read with, never the key itself.
 */
private data class FileSignature(
    val path: String,
    val size: Long,
    val lastModified: Long,
    val keyFingerprint: String
)

/**
 * The metadata a read produced and whether all required files could be accessed. An incomplete
 * read can provide presentation context but cannot establish absence or acknowledge an edit.
 */
private data class MetadataRead(
    val metadata: MetadataV3,
    val isComplete: Boolean,
) {
    fun observe(): MetadataObservation =
        if (isComplete) MetadataObservation.Available(metadata) else MetadataObservation.Unavailable(metadata)
}

/**
 * The outcome of reading one metadata file.
 */
private sealed interface FileRead {
    data class Decoded(
        val metadata: MetadataV3,
        val signature: FileSignature?
    ) : FileRead

    /** The file was already merged into the canonical file earlier in this process. */
    data object AlreadyMerged : FileRead

    /** The file does not exist. */
    data object Absent : FileRead

    /** The file exists and is empty, so it carries no data. */
    data object Empty : FileRead

    /** The file was read but does not decrypt or parse. */
    data object Undecodable : FileRead

    /**
     * The file's size or content could not be read: a [SecurityException] or an unexpected
     * exception on the first attempt, or another [IOException] after every retry.
     */
    data object Unreadable : FileRead
}

private val FileRead.hasKnownContents: Boolean
    get() = this != FileRead.Unreadable && this != FileRead.Undecodable

private fun FileRead.decoded(): MetadataV3? = (this as? FileRead.Decoded)?.metadata

private fun defaultAccountMetadata() =
    AccountMetadataV3(
        bookmarked = emptyList(),
        read = emptyList(),
        annotations = emptyList(),
        swaps =
            SwapsMetadataV3(
                swapIds = emptyList(),
                lastUsedAssetHistory = emptySet()
            ),
    )

private fun defaultBookmarkMetadata(txId: String) =
    BookmarkMetadataV3(
        txId = txId,
        lastUpdated = Instant.now(),
        isBookmarked = false
    )

private fun defaultAnnotationMetadata(txId: String) =
    AnnotationMetadataV3(
        txId = txId,
        lastUpdated = Instant.now(),
        content = null
    )

private fun <T : Any> List<T>.replaceOrAdd(predicate: (T) -> Boolean, transform: (T?) -> T): List<T> {
    val index = this.indexOfFirst(predicate)
    return if (index != -1) {
        this
            .toMutableList()
            .apply {
                set(index, transform(this[index]))
            }.toList()
    } else {
        this + transform(null)
    }
}

private fun <T : Any> List<T>.update(predicate: (T) -> Boolean, transform: (T) -> T): List<T> {
    val index = this.indexOfFirst(predicate)
    return if (index != -1) {
        this
            .toMutableList()
            .apply {
                set(index, transform(this[index]))
            }.toList()
    } else {
        this
    }
}

/**
 * Merges [other] into this metadata by one rule: the newer timestamp wins and older data is
 * dropped. A tie keeps this side, the accumulator, which starts with the first candidate in
 * listing order: the canonical file when present.
 */
private fun MetadataV3.merge(other: MetadataV3): MetadataV3 =
    MetadataV3(
        lastUpdated = maxOf(lastUpdated, other.lastUpdated),
        accountMetadata =
            accountMetadata.merge(
                other = other.accountMetadata,
                otherIsNewer = other.lastUpdated > lastUpdated
            )
    )

/**
 * The appearance comes from the side whose own [AccountAppearanceMetadataV3.lastUpdated] is newer, a
 * tie keeping this side; a side without one never removes the other's.
 */
private fun AccountMetadataV3.merge(other: AccountMetadataV3, otherIsNewer: Boolean): AccountMetadataV3 =
    AccountMetadataV3(
        bookmarked = bookmarked.mergeById(other.bookmarked, idOf = { it.txId }, lastUpdatedOf = { it.lastUpdated }),
        read = (read.toSet() + other.read).toList(),
        annotations = annotations.mergeById(other.annotations, idOf = { it.txId }, lastUpdatedOf = { it.lastUpdated }),
        swaps = swaps.merge(other.swaps, otherIsNewer),
        appearance = listOfNotNull(appearance, other.appearance).maxByOrNull { it.lastUpdated }
    )

/**
 * Swaps compare [SwapMetadataV3.lastUpdated], the time the swap was last marked with
 * [MetadataDataSourceImpl.markTxAsSwap], which [MetadataDataSourceImpl.updateSwap] keeps because it
 * is the activity-list time. [SwapsMetadataV3.lastUsedAssetHistory] is an ordered
 * recency list, not a union: it comes whole from the side whose top-level timestamp is newer.
 */
private fun SwapsMetadataV3.merge(other: SwapsMetadataV3, otherIsNewer: Boolean): SwapsMetadataV3 =
    SwapsMetadataV3(
        swapIds = swapIds.mergeById(
            other.swapIds,
            idOf = { it.depositAddress },
            lastUpdatedOf = { it.lastUpdated },
            mergeOnTie = SwapMetadataV3::mergeStatus,
        ).withBoundedQuoteEvidence(),
        lastUsedAssetHistory =
            (if (otherIsNewer) other.lastUsedAssetHistory else lastUsedAssetHistory)
                .take(MAX_SWAP_ASSETS_IN_HISTORY)
                .toSet()
    )

private fun SwapMetadataV3.mergeStatus(candidate: SwapMetadataV3): SwapMetadataV3 {
    val sameRoute = reviewedIdentity == candidate.reviewedIdentity && provider == candidate.provider
    val sameAssets = fromAsset == candidate.fromAsset && toAsset == candidate.toAsset
    if (!sameRoute || !sameAssets) return this
    val newer = hasNewerStatus(candidate)
    val (selected, earlier) = if (newer) candidate to this else this to candidate
    return selected.copy(
        fundingNotSubmitted = fundingNotSubmitted or candidate.fundingNotSubmitted,
    ).mergeStatusAmounts(
        earlier = earlier,
        keepEarlierAmounts = selected.status == earlier.status || newer,
        quoted = quotedAmountOut ?: candidate.quotedAmountOut,
    )
}

private fun SwapMetadataV3.mergeStatusAmounts(
    earlier: SwapMetadataV3,
    keepEarlierAmounts: Boolean,
    quoted: BigDecimal?,
): SwapMetadataV3 {
    val preferred = copy(
        observedRefundAmount = observedRefundAmount ?: earlier.observedRefundAmount.takeIf { keepEarlierAmounts },
    )
    val executed = executedAmountOut ?: earlier.executedAmountOut.takeIf {
        keepEarlierAmounts && status.canRetainExecutionFrom(earlier.status)
    }
    val legacy = legacySuccessfulOutput ?: earlier.legacySuccessfulOutput
    return if (status == SwapStatus.SUCCESS && executed == null && legacy != null) {
        preferred.copy(amountOutFormatted = legacy, quotedAmountOut = null)
    } else {
        preferred.withOutput(quoted = quoted, executed = executed)
    }
}

private fun SwapMetadataV3.hasNewerStatus(candidate: SwapMetadataV3): Boolean {
    val candidateStatus = candidate.status
    val timestamp = candidate.statusUpdatedAt
    if (candidateStatus == null || timestamp == null) return false
    return (statusUpdatedAt == null || timestamp > statusUpdatedAt) &&
        acceptsStatus(candidateStatus, timestamp, candidate.executedAmountOut, candidate.observedRefundAmount)
}

private fun SwapStatus?.canRetainExecutionFrom(previous: SwapStatus?): Boolean =
    this != SwapStatus.SUCCESS || previous == SwapStatus.SUCCESS

/**
 * Unions two entry lists by [idOf], keeping whichever entry's [lastUpdatedOf] is newer whenever
 * the same id appears twice, within one list or across both. A tie keeps the earlier entry
 * unless [mergeOnTie] combines them.
 */
private fun <T> List<T>.mergeById(
    other: List<T>,
    idOf: (T) -> String,
    lastUpdatedOf: (T) -> Instant,
    mergeOnTie: (T, T) -> T = { current, _ -> current },
): List<T> {
    val merged = LinkedHashMap<String, T>()
    (this + other).forEach { candidate ->
        val id = idOf(candidate)
        val current = merged[id]
        if (current == null) {
            merged[id] = candidate
            return@forEach
        }
        val recency = lastUpdatedOf(candidate).compareTo(lastUpdatedOf(current))
        when {
            recency > 0 -> merged[id] = candidate
            recency == 0 -> merged[id] = mergeOnTie(current, candidate)
        }
    }
    return merged.values.toList()
}

private const val MAX_SWAP_ASSETS_IN_HISTORY = 10
private const val MAX_RETAINED_SIGNED_QUOTES = 64

private fun List<SwapMetadataV3>.withBoundedQuoteEvidence(): List<SwapMetadataV3> {
    val withEvidence = filter { it.signedQuoteEvidence != null }
    if (withEvidence.size <= MAX_RETAINED_SIGNED_QUOTES) return this
    val retained = withEvidence.asReversed().sortedByDescending { it.lastUpdated }
        .take(MAX_RETAINED_SIGNED_QUOTES)
        .mapTo(mutableSetOf()) { it.depositAddress }
    return map { swap ->
        if (swap.signedQuoteEvidence != null && swap.depositAddress !in retained) {
            swap.copy(signedQuoteEvidence = null)
        } else {
            swap
        }
    }
}

private const val READ_ATTEMPTS = 3

private val READ_RETRY_DELAY = 75.milliseconds
