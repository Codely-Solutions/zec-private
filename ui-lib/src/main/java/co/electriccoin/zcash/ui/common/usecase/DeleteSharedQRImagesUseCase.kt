package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

internal const val VK_QR_FILENAME_PREFIX = "zodl_viewing_key_qr_"

/** Purges all viewing-key QR attachments during wallet reset. */
class DeleteSharedQRImagesUseCase(
    private val context: Context
) {
    suspend fun deleteViewingKeyImages() = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_SUBDIR)
        if (!Files.notExists(directory.toPath())) {
            val owned = checkNotNull(directory.listFiles { file ->
                file.name.startsWith(VK_QR_FILENAME_PREFIX) && file.extension == "png"
            }) { "Could not read the QR share cache" }
            owned.forEach { Files.deleteIfExists(it.toPath()) }
        }
    }
}
