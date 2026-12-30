package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.util.SecretBytes
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import org.junit.Assume.assumeNoException
import java.io.File
import java.io.FileFilter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [MetadataStorageProviderImpl] naming, listing, creating, setting aside and deleting an account's
 * metadata files.
 */
class MetadataStorageProviderTest {
    private val filesDir = createTempDirectory("metadata-storage-provider-test").toFile()
    private val metadataDir = File(filesDir, "metadata")
    private val provider: MetadataStorageProvider =
        MetadataStorageProviderImpl(
            directorySync = DirectorySync {},
            context =
                mockk<Context> {
                    every { filesDir } returns this@MetadataStorageProviderTest.filesDir
                },
            currentTimeMillis = { NOW }
        )

    @AfterTest
    fun deleteTempDir() {
        filesDir.deleteRecursively()
    }

    @Test
    fun interruptedDirectoryCreationRequiresParentSyncOnRetry() {
        var attempts = 0
        val recovering = MetadataStorageProviderImpl(
            context = mockk { every { filesDir } returns this@MetadataStorageProviderTest.filesDir },
            directorySync = DirectorySync {
                attempts += 1
                if (attempts == 1) throw IOException("Synthetic parent sync failure")
            }
        )
        val key = metadataKey(0)
        assertFailsWith<IOException> { recovering.getOrCreateStorageFile(key) }
        assertTrue(metadataDir.isDirectory)
        assertFalse(File(metadataDir, key.fileIdentifier()).exists())

        assertTrue(recovering.getOrCreateStorageFile(key).exists())
        assertEquals(2, attempts)
    }

    @Test
    fun getStorageFilesReturnsNothingWhenNothingExists() {
        val key = metadataKey(0, 1)

        assertEquals(emptyList(), provider.getStorageFiles(key))
    }

    @Test
    fun getStorageFilesReturnsTheCanonicalFileWhenOnlyItExists() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifiers().first(), contents = "canonical")

        assertEquals(listOf(canonicalFile), provider.getStorageFiles(key))
    }

    @Test
    fun getStorageFilesReturnsAFileNamedAfterANonCanonicalKeyToo() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifiers().first(), contents = "canonical")
        val legacyFile = metadataFile(key.fileIdentifiers()[1], contents = "legacy")

        val result = provider.getStorageFiles(key)

        assertEquals(listOf(canonicalFile, legacyFile), result)
    }

    @Test
    fun getStorageFilesSkipsAnIdentifierWithNoFileOnDisk() {
        val key = metadataKey(0, 1)
        val legacyFile = metadataFile(key.fileIdentifiers()[1], contents = "legacy")

        assertEquals(listOf(legacyFile), provider.getStorageFiles(key))
    }

    @Test
    fun getOrCreateStorageFileCreatesTheCanonicalFileWhenNothingExists() {
        val key = metadataKey(0, 1)

        val result = provider.getOrCreateStorageFile(key)

        assertEquals(key.fileIdentifiers().first(), result.name)
        assertTrue(result.exists())
    }

    @Test
    fun getOrCreateStorageFileReturnsTheExistingCanonicalFileWithoutTouchingIt() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifiers().first(), contents = "canonical")

        val result = provider.getOrCreateStorageFile(key)

        assertEquals(canonicalFile, result)
        assertEquals("canonical", result.readText())
    }

    @Test
    fun getStorageFilesReturnsFilesSetAsideUnderEveryIdentifierAfterTheirOwnFile() {
        val key = metadataKey(0, 1)
        val (canonicalName, legacyName) = key.fileIdentifiers()
        val canonicalFile = metadataFile(canonicalName, contents = "canonical")
        val canonicalAside = metadataFile("$canonicalName.undecodable-1", contents = "aside")
        val legacyAside = metadataFile("$legacyName.undecodable-2", contents = "aside")
        metadataFile("unrelated.undecodable-3", contents = "other")

        assertEquals(listOf(canonicalFile, canonicalAside, legacyAside), provider.getStorageFiles(key))
    }

    @Test
    fun aListedFileThatDisappearsBeforeInspectionStopsTheMerge() {
        val key = metadataKey(0, 1)
        val (name, legacy) = key.fileIdentifiers()
        val canonical = metadataFile(name, "unchanged")
        for (missing in listOf(legacy, "$legacy.undecodable-1")) {
            val staleListing = object : File(metadataDir.path) {
                override fun listFiles(): Array<File> = arrayOf(canonical, File(metadataDir, missing))
            }
            val storage = spyk(provider)
            every { storage["getOrCreateMetadataDir"]() } returns staleListing
            assertFailsWith<IOException> { storage.getStorageFiles(key) }
        }
        assertEquals("unchanged", canonical.readText())
    }

    @Test
    fun getStorageFilesThrowsWhenTheDirectoryCannotBeListed() {
        filesDir.mkdirs()
        metadataDir.writeText("not a directory")

        assertFailsWith<IOException> { provider.getStorageFiles(metadataKey(0, 1)) }
    }

    @Test
    fun setAsideUndecodableRenamesTheFileWhereTheListingStillFindsIt() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifier(), contents = "canonical")

        assertTrue(provider.setAsideUndecodable(canonicalFile))

        assertFalse(canonicalFile.exists())
        val setAside = provider.getStorageFiles(key).single()
        assertTrue(setAside.name.startsWith(key.fileIdentifier() + ".undecodable-"))
        assertEquals("canonical", setAside.readText())
    }

    @Test
    fun setAsideUndecodableRetriesUnderTheNextMillisecondWhenTheNameIsTaken() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifier(), contents = "canonical")
        val earlier = metadataFile("${key.fileIdentifier()}.undecodable-$NOW", contents = "earlier")

        assertTrue(provider.setAsideUndecodable(canonicalFile))

        assertFalse(canonicalFile.exists())
        assertEquals("earlier", earlier.readText())
        assertEquals("canonical", File(metadataDir, "${key.fileIdentifier()}.undecodable-${NOW + 1}").readText())
    }

    @Test
    fun setAsideUndecodableNeverReplacesAnExistingFile() {
        val key = metadataKey(0, 1)
        val canonicalFile = metadataFile(key.fileIdentifier(), contents = "canonical")
        val first = metadataFile("${key.fileIdentifier()}.undecodable-$NOW", contents = "first")
        val second = metadataFile("${key.fileIdentifier()}.undecodable-${NOW + 1}", contents = "second")

        assertFalse(provider.setAsideUndecodable(canonicalFile))

        assertEquals("canonical", canonicalFile.readText())
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test
    fun sizeOfReportsAnEmptyFileAsZero() {
        val file = metadataFile(metadataKey(0, 1).fileIdentifier())

        assertEquals(0L, provider.sizeOf(file))
    }

    @Test
    fun lastModifiedOfReadsTheFileModificationTime() {
        val file = metadataFile(metadataKey(0, 1).fileIdentifier(), contents = "data")
        file.setLastModified(LAST_MODIFIED)

        assertEquals(LAST_MODIFIED, provider.lastModifiedOf(file))
    }

    @Test
    fun lastModifiedOfThrowsForAMissingFile() {
        assertFailsWith<NoSuchFileException> { provider.lastModifiedOf(File(metadataDir, "missing")) }
    }

    @Test
    fun sizeOfThrowsForAMissingFileInsteadOfReportingZero() {
        assertFailsWith<NoSuchFileException> { provider.sizeOf(File(metadataDir, "missing")) }
    }

    @Test
    fun deleteStorageFilesRemovesOwnedVariantsAndPreservesUnrelatedPaths() {
        val key = metadataKey(0, 1)
        val (canonicalName, legacyName) = key.fileIdentifiers()
        val keyFiles =
            listOf(
                metadataFile(canonicalName, contents = "canonical"),
                metadataFile("$canonicalName.tmp", contents = "partial"),
                metadataFile("$canonicalName.undecodable-1", contents = "aside"),
                metadataFile(legacyName, contents = "legacy"),
                metadataFile("$legacyName.tmp", contents = "partial"),
                metadataFile("$legacyName.undecodable-2", contents = "aside"),
            )
        val unrelated = listOf(
            metadataFile("unrelated", contents = "other"),
            metadataFile("$canonicalName.save", contents = "other"),
            metadataFile("$legacyName.undecodable-note", contents = "other"),
            metadataFile("zashi-metadata-note.tmp", contents = "other"),
        )
        val nested = File(metadataDir, "archive").apply { mkdirs() }
        val nestedFile = File(nested, canonicalName).apply { writeText("other") }

        repeat(2) { provider.deleteStorageFiles() }

        assertEquals(emptyList(), keyFiles.filter { it.exists() })
        (unrelated + nestedFile).forEach { assertEquals("other", it.readText()) }
    }

    @Test
    fun deleteStorageFilesFailsWhenListingFails() {
        val key = metadataKey(0, 1)
        val (canonicalName, legacyName) = key.fileIdentifiers()
        val namedFiles =
            listOf(
                metadataFile(canonicalName, contents = "canonical"),
                metadataFile("$canonicalName.tmp", contents = "partial"),
                metadataFile(legacyName, contents = "legacy"),
            )
        // Permission changes cannot reliably force listFiles to fail on Windows or as root.
        val unreadable = object : File(metadataDir.path) {
            override fun listFiles(filter: FileFilter?): Array<File>? = null
        }
        val storage = spyk(provider)
        every { storage["getOrCreateMetadataDir"]() } returns unreadable
        val error = assertFailsWith<IOException> { storage.deleteStorageFiles() }
        assertEquals("Failed to list metadata files", error.message)
        assertTrue(namedFiles.all { it.exists() })
    }

    @Test
    fun getStorageFilesSkipsADirectoryNamedAfterAnIdentifier() {
        val key = metadataKey(0, 1)
        File(metadataDir, key.fileIdentifier()).mkdirs()
        val legacyFile = metadataFile(key.fileIdentifiers()[1], contents = "legacy")

        assertEquals(listOf(legacyFile), provider.getStorageFiles(key))
    }

    @Test
    fun deleteStorageFilesKeepsGoingPastAFileItCannotDelete() {
        val key = metadataKey(0, 1)
        val undeletable = File(metadataDir, key.fileIdentifier()).apply { mkdirs() }
        File(undeletable, "child").writeText("keeps the directory non-empty")
        val legacyFile = metadataFile(key.fileIdentifiers()[1], contents = "legacy")

        assertFailsWith<IOException> { provider.deleteStorageFiles() }

        assertTrue(undeletable.exists())
        assertFalse(legacyFile.exists())
    }

    @Test
    fun deleteStorageFilesUnlinksOwnedNameWithoutFollowingItsTarget() {
        val unrelated = File(filesDir, "unrelated").apply { writeText("other") }
        metadataDir.mkdir()
        val link = File(metadataDir, metadataKey(0).fileIdentifier()).toPath()
        try {
            runCatchingRecoverable { Files.createSymbolicLink(link, unrelated.toPath()) }
                .onFailure { assumeNoException(it) }

            provider.deleteStorageFiles()

            assertFalse(Files.isSymbolicLink(link))
            assertEquals("other", unrelated.readText())
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test
    fun deleteStorageFilesRefusesASymlinkedMetadataDirectory() {
        val otherDirectory = File(filesDir, "other").apply { mkdir() }
        val unrelated = File(otherDirectory, metadataKey(0).fileIdentifier()).apply { writeText("other") }
        val link = metadataDir.toPath()
        try {
            runCatchingRecoverable { Files.createSymbolicLink(link, otherDirectory.toPath()) }
                .onFailure { assumeNoException(it) }

            assertFailsWith<IOException> { provider.deleteStorageFiles() }
            assertEquals("other", unrelated.readText())
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test
    fun deleteStorageFilesReportsUnavailableStorage() {
        val failingProvider =
            MetadataStorageProviderImpl(
                directorySync = DirectorySync {},
                context =
                    mockk<Context> {
                        every { filesDir } throws IllegalStateException("no storage")
                    }
            )

        assertFailsWith<IllegalStateException> { failingProvider.deleteStorageFiles() }
    }

    private fun metadataFile(identifier: String, contents: String = ""): File {
        metadataDir.mkdirs()
        return File(metadataDir, identifier).apply { writeText(contents) }
    }

    private fun metadataKey(vararg seeds: Int) =
        MetadataKey(
            bytes =
                seeds.map { seed ->
                    SecretBytes.copyFrom(ByteArray(SEED_SIZE) { (it + seed).toByte() }, InsecureSecretKeyAccess.get())
                }
        )

    private companion object {
        const val SEED_SIZE = 32
        const val NOW = 1_000L
        const val LAST_MODIFIED = 1_700_000_000_000L
    }
}
