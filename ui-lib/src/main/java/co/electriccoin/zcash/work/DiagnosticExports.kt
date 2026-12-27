package co.electriccoin.zcash.work

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

private val DIAGNOSTIC_COPY = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}_.+")

/** Wallet write admission serializes exports with reset. The scheduled worker may still delete a file. */
internal fun clearDiagnosticExports(directory: Path) {
    if (Files.notExists(directory, NOFOLLOW_LINKS)) return
    check(Files.isDirectory(directory, NOFOLLOW_LINKS)) { "Invalid diagnostic export directory" }
    Files.newDirectoryStream(directory) { DIAGNOSTIC_COPY.matches(it.fileName.toString()) }.use { files ->
        files.forEach(::removeDiagnosticCopy)
    }
}

private fun removeDiagnosticCopy(file: Path) {
    try {
        if (Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile) {
            Files.deleteIfExists(file)
        }
    } catch (_: NoSuchFileException) {
        // Scheduled deletion won the race.
    }
}
