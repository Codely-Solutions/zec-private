package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import co.electriccoin.zcash.ui.common.serialization.METADATA_FILE_IDENTIFIER_SIZE
import co.electriccoin.zcash.ui.common.serialization.metadata.METADATA_FILE_IDENTIFIER_PREFIX
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption

interface MetadataStorageProvider {
    /**
     * Every existing file of [key], in [MetadataKey.fileIdentifiers] order, each identifier's own
     * file followed by the files set aside under it by [setAsideUndecodable], oldest first. This
     * order is a contract: a merge breaks timestamp ties in favour of the earlier file, so the
     * canonical file, listed first, wins a tie. Throws when the files cannot be listed, so a
     * listing failure never reads as "no files".
     */
    fun getStorageFiles(key: MetadataKey): List<File>

    /** Resolves the canonical path without creating a metadata file. */
    fun getStorageFile(key: MetadataKey): File

    fun getOrCreateStorageFile(key: MetadataKey): File

    /**
     * The size of [file] in bytes. Throws [java.nio.file.NoSuchFileException] when it does not
     * exist and another [IOException] when its size cannot be read, never reporting 0 for either.
     */
    fun sizeOf(file: File): Long

    /**
     * The last modification time of [file] in epoch milliseconds. Throws an [IOException] when it
     * cannot be read.
     */
    fun lastModifiedOf(file: File): Long

    /**
     * Renames [file] to "<name>.undecodable-<epochMillis>", where [getStorageFiles] still finds it,
     * and returns whether the rename landed. Never replaces an existing file.
     */
    fun setAsideUndecodable(file: File): Boolean

    /**
     * Deletes locally stored account metadata, including files for removed accounts and wallets
     * retained by earlier resets. Only direct children matching the generated storage names are
     * targets. An unsuccessful deletion or directory sync must fail the reset.
     */
    fun deleteStorageFiles()
}

class MetadataStorageProviderImpl(
    private val context: Context,
    private val directorySync: DirectorySync,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis
) : MetadataStorageProvider {
    private var parentSynced = false
    /**
     * A key derived in a different preference order can leave data under more than one of [key]'s
     * names; merging them back into the canonical file is the caller's job, not this one's.
     */
    override fun getStorageFiles(key: MetadataKey): List<File> {
        val dir = getOrCreateMetadataDir()
        val dirFiles = dir.listFiles() ?: throw IOException("Failed to list metadata files")
        return key
            .fileIdentifiers()
            .flatMap { identifier ->
                val setAside =
                    dirFiles
                        .filter { it.isFile && it.name.startsWith(identifier + UNDECODABLE_INFIX) }
                        .sortedBy { it.name }
                listOf(File(dir, identifier)).filter { it.isFile } + setAside
            }
    }

    override fun getStorageFile(key: MetadataKey): File =
        File(getOrCreateMetadataDir(), key.fileIdentifier())

    override fun getOrCreateStorageFile(key: MetadataKey): File {
        val file = getStorageFile(key)
        if (!file.exists()) {
            file.createNewFile()
        }
        return file
    }

    override fun sizeOf(file: File): Long = Files.size(file.toPath())

    override fun lastModifiedOf(file: File): Long = Files.getLastModifiedTime(file.toPath()).toMillis()

    /**
     * A name already taken by an earlier set-aside in the same millisecond gets one retry under the
     * next millisecond.
     */
    override fun setAsideUndecodable(file: File): Boolean {
        val millis = currentTimeMillis()
        return moveAside(file, millis) || moveAside(file, millis + 1)
    }

    private fun moveAside(file: File, millis: Long): Boolean =
        try {
            Files.move(file.toPath(), File(file.parentFile, file.name + UNDECODABLE_INFIX + millis).toPath())
            true
        } catch (_: FileAlreadyExistsException) {
            false
        }

    override fun deleteStorageFiles() {
        val dir = getOrCreateMetadataDir()
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Metadata directory is unavailable")
        }
        val targets = dir.listFiles { file -> ownedFileName.matches(file.name) }
            ?: throw IOException("Failed to list metadata files")
        var failed = false
        targets.forEach { file ->
            val path = file.toPath()
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ||
                runCatchingRecoverable { Files.deleteIfExists(path) }.isFailure
            ) {
                failed = true
            }
        }
        if (failed) throw IOException("Could not remove all wallet metadata")
        directorySync.sync(dir)
    }

    private fun getOrCreateMetadataDir(): File {
        val filesDir = context.filesDir
        val metadataDir = File(filesDir, "metadata")
        if (!metadataDir.exists()) {
            Files.createDirectory(metadataDir.toPath())
        }
        if (!parentSynced) {
            directorySync.sync(filesDir)
            parentSynced = true
        }
        return metadataDir
    }

    private companion object {
        val ownedFileName = Regex(
            "$METADATA_FILE_IDENTIFIER_PREFIX[0-9a-f]{${METADATA_FILE_IDENTIFIER_SIZE * 2}}" +
                "(?:${Regex.escape(METADATA_TEMP_FILE_SUFFIX)}|${Regex.escape(UNDECODABLE_INFIX)}-?[0-9]+)?"
        )
    }
}

private const val UNDECODABLE_INFIX = ".undecodable-"

/**
 * The suffix of the temporary file a metadata write lands in before it replaces the target.
 */
internal const val METADATA_TEMP_FILE_SUFFIX = ".tmp"

/**
 * [runCatching] for metadata file work that rethrows an [Error] or a [CancellationException]
 * instead of turning it into a failed [Result].
 */
internal inline fun <T> runCatchingRecoverable(block: () -> T): Result<T> =
    runCatching(block).onFailure { e -> if (e is Error || e is CancellationException) throw e }
