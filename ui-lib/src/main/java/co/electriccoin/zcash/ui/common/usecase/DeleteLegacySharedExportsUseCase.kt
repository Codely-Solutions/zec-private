package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class DeleteLegacySharedExportsUseCase(private val context: Context) {
    suspend operator fun invoke() = withContext(Dispatchers.IO) {
        val cache = context.cacheDir.toPath()
        val taxDirectory = cache.resolve("tax_exports")
        for (directory in listOf(cache, taxDirectory)) {
            if (Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                Files.newDirectoryStream(directory) { path ->
                    LEGACY_CSV.matches(path.fileName.toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS)
                }.use { paths -> paths.forEach { Files.deleteIfExists(it) } }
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

    private companion object {
        val LEGACY_CSV = Regex("(Zodl|Keystone|Ledger|View_Only)_Transaction_History_[0-9]{4}\\.csv")
        val WALLET_QR = Regex(
            "(?:zcash_address_qr_|zip_321_request_qr_|swap_deposit_address_|" +
                "zodl_viewing_key_qr_(?:[a-f0-9-]{36}_)?)(?:handoff-)?[0-9]+\\.png"
        )
    }
}
