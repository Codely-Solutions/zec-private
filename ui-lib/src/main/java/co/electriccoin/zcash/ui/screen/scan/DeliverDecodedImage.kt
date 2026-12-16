package co.electriccoin.zcash.ui.screen.scan

import android.content.ActivityNotFoundException
import androidx.compose.runtime.MutableState

internal fun launchGalleryPicker(
    pending: MutableState<((ImageToQrCodeResult?) -> Unit)?>,
    handler: ((ImageToQrCodeResult?) -> Unit)?,
    launch: () -> Unit,
    unavailable: () -> Unit,
) {
    pending.value = handler
    try {
        launch()
        return
    } catch (_: ActivityNotFoundException) {
        // No gallery provider installed.
    } catch (_: SecurityException) {
        // Device policy can disallow the picker.
    }
    pending.value = null
    handler?.invoke(null)
    unavailable()
}

internal suspend fun deliverDecodedImage(
    handler: (ImageToQrCodeResult?) -> Unit,
    decode: suspend () -> ImageToQrCodeResult,
) {
    var decoded = false
    val result = try {
        decode().also { decoded = true }
    } finally {
        if (!decoded) handler(null)
    }
    handler(result)
}
