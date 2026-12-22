package co.electriccoin.zcash.ui.common.usecase

import android.content.ClipboardManager
import android.content.Context
import co.electriccoin.zcash.spackle.getSystemService

/**
 * Clears the primary clip, e.g. once a pasted secret has been taken in, so it does not stay on the clipboard. Below
 * Android 9, which has no API to clear it, the clip is replaced by an empty one.
 */
class ClearClipboardUseCase(
    private val context: Context
) {
    @Suppress("TooGenericExceptionCaught")
    operator fun invoke(owner: PasteOwner) {
        try {
            val clipboard = context.getSystemService<ClipboardManager>()
            if (clipboard.primaryClipDescription?.timestamp != owner.timestamp) return
            val clip = clipboard.primaryClip ?: return
            if (owner.matches(clip)) clearRecoveryClipboard(clipboard)
        } catch (_: RuntimeException) {
            // Loss of foreground access must not fail an accepted paste.
        }
    }
}
