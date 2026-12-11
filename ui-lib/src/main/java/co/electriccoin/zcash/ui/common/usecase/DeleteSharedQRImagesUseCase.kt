package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

internal const val VK_QR_FILENAME_PREFIX = "zodl_viewing_key_qr_"

/** Purges wallet QR attachments during Reset. Their scheduled sharing window survives ordinary startup. */
class DeleteSharedQRImagesUseCase(
    private val context: Context
) {
    suspend fun deleteWalletImages() = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_SUBDIR)
        if (!Files.notExists(directory.toPath())) {
            val owned = checkNotNull(directory.listFiles { file ->
                (file.name.startsWith(VK_QR_FILENAME_PREFIX) && file.extension == "png") ||
                    WALLET_HANDOFF_QR.matches(file.name)
            }) { "Could not read the QR share cache" }
            owned.forEach { Files.deleteIfExists(it.toPath()) }
        }
    }

    private companion object {
        val WALLET_HANDOFF_QR = Regex(
            "(?:zcash_address_qr_|zip_321_request_qr_|swap_deposit_address_)handoff-[0-9]+\\.png"
        )
    }
}
