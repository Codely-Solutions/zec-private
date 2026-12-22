package co.electriccoin.zcash.ui.screen.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job

/** Keep the request in the scanner VM. A recreated screen supplies its own delivery callback. */
class ScanImageRequest {
    private class Request(val permits: () -> Boolean) {
        var processing = false
    }

    private var active by mutableStateOf<Request?>(null)
    private var generation = 0L
    val pending get() = active != null

    fun cameraPermission(): () -> Boolean {
        val captured = generation
        return { !pending && captured == generation }
    }

    fun begin(
        permits: () -> Boolean,
        consume: (ImageToQrCodeResult, () -> Boolean) -> Job,
    ): ((ImageToQrCodeResult?) -> Unit)? {
        if (pending || !permits()) return null
        generation++
        active = Request(permits)
        return restore(consume)
    }

    fun restore(consume: (ImageToQrCodeResult, () -> Boolean) -> Job): ((ImageToQrCodeResult?) -> Unit)? {
        val request = active ?: return null
        return { image ->
            if (active === request && !request.processing) {
                request.processing = true
                if (image == null || !request.permits()) {
                    finish(request)
                } else {
                    consume(image, request.permits).invokeOnCompletion { finish(request) }
                }
            }
        }
    }

    private fun finish(request: Request) {
        if (active === request) {
            generation++
            active = null
        }
    }
}
