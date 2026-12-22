package co.electriccoin.zcash.ui.screen.scan

import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScanImageRequestTest {
    @Test
    fun restoredHandlerExcludesCameraThroughProcessingAndDropsRevokedResults() {
        val request = ScanImageRequest()
        val initial = request.cameraPermission()
        var allowed = true
        val job = Job()
        val first = requireNotNull(request.begin({ allowed }) { _, _ -> error("old screen") })
        assertFalse(initial())
        val during = request.cameraPermission()
        assertNull(request.begin({ true }) { _, _ -> error("duplicate") })
        val restored = requireNotNull(request.restore { _, _ -> job })
        restored(ImageToQrCodeResult.NoCode)
        first(null)
        assertTrue(request.pending)
        job.complete()
        assertFalse(during())
        assertTrue(request.cameraPermission()())
        val revoked = requireNotNull(request.begin({ allowed }) { _, _ -> error("revoked") })
        allowed = false
        revoked(ImageToQrCodeResult.NoCode)
        assertFalse(request.pending)
        requireNotNull(request.begin({ true }) { _, _ -> error("cancelled") })(null)
        assertTrue(request.cameraPermission()())
    }
}
