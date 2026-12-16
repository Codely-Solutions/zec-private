package co.electriccoin.zcash.ui.screen.scan

import android.content.ActivityNotFoundException
import androidx.compose.runtime.mutableStateOf
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class GalleryLaunchTest {
    @Test
    fun missingOrRestrictedGalleryReleasesTheOwnerBeforeRetry() {
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            val pending = mutableStateOf<((ImageToQrCodeResult?) -> Unit)?>(null)
            val events = mutableListOf<String>()
            val handler: (ImageToQrCodeResult?) -> Unit = {
                assertNull(it)
                assertNull(pending.value)
                events.add("cancelled")
            }
            launchGalleryPicker(pending, handler, { throw failure }) { events.add("unavailable") }
            assertEquals(listOf("cancelled", "unavailable"), events)
            launchGalleryPicker(pending, handler, { events.add("opened") }) { error("unexpected refusal") }
            assertSame(handler, pending.value)
            assertEquals("opened", events.last())
        }
    }
}
