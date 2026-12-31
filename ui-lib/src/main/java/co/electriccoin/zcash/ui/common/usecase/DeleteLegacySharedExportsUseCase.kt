package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import co.electriccoin.zcash.work.DeleteDiagnosticExportWorker
import co.electriccoin.zcash.work.clearDiagnosticExports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class DeleteLegacySharedExportsUseCase(private val context: Context) {
    suspend operator fun invoke() = withContext(Dispatchers.IO) {
        val cache = context.cacheDir.toPath()
        clearDiagnosticExports(cache.resolve(DeleteDiagnosticExportWorker.DIRECTORY))
        val taxDirectory = cache.resolve(DeleteDiagnosticExportWorker.TAX_DIRECTORY)
        if (Files.isDirectory(taxDirectory, NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(taxDirectory) { path ->
                DeleteDiagnosticExportWorker.TAX_PATTERN.matches(path.fileName.toString()) &&
                    Files.isDirectory(path, NOFOLLOW_LINKS)
            }.use { folders ->
                folders.forEach(::removeStagedTaxReport)
            }
        }
        for (directory in listOf(cache, taxDirectory)) {
            if (Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                deleteCsvFiles(directory)
            }
        }
        val pcztDirectory = cache.resolve("pczt_exports")
        val legacyPczt = pcztDirectory.resolve("pczt")
        if (Files.isDirectory(pcztDirectory, NOFOLLOW_LINKS) && Files.isRegularFile(legacyPczt, NOFOLLOW_LINKS)) {
            Files.deleteIfExists(legacyPczt)
        }
        val qrDirectory = cache.resolve(CACHE_SUBDIR)
        if (Files.isDirectory(qrDirectory, NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(qrDirectory) { path ->
                    WALLET_QR.matches(path.fileName.toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS)
            }.use { paths -> paths.forEach { Files.deleteIfExists(it) } }
        }
    }

    internal fun removeStagedTaxReport(folder: Path) {
        try {
            deleteCsvFiles(folder, staged = true)
            Files.deleteIfExists(folder)
        } catch (_: NoSuchFileException) {
            // Scheduled cleanup may have removed the directory since enumeration.
        } catch (_: DirectoryNotEmptyException) {
            // Preserve unrelated files.
        }
    }

    private fun deleteCsvFiles(directory: Path, staged: Boolean = false) {
        Files.newDirectoryStream(directory) { path ->
            val name = path.fileName.toString()
            (LEGACY_CSV.matches(name) || staged && CURRENT_CSV.matches(name)) &&
                Files.isRegularFile(path, NOFOLLOW_LINKS)
        }.use { paths -> paths.forEach { Files.deleteIfExists(it) } }
    }

    private companion object {
        val CURRENT_CSV = Regex("(?:Incomplete_)?Transaction_History_[0-9]{4}_[a-f0-9]{8}\\.csv")
        val LEGACY_CSV = Regex("(Zodl|Keystone|Ledger|View_Only)_Transaction_History_[0-9]{4}\\.csv")
        val WALLET_QR = Regex(
            "(?:zcash_address_qr_|zip_321_request_qr_|swap_deposit_address_|" +
                "zodl_viewing_key_qr_(?:[a-f0-9-]{36}_)?)(?:handoff-)?[0-9]+\\.png"
        )
    }
}
