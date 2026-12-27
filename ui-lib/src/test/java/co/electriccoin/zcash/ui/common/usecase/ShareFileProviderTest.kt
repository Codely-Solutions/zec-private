package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.R
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareFileProviderTest {
    @Test
    fun packagedProviderOnlySharesStagedExports() {
        val roots = mutableListOf<String>()
        val resources = RuntimeEnvironment.getApplication().resources
        resources.getXml(R.xml.share_file_provider_paths).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.depth > 1) {
                    assertEquals("cache-path", xml.name)
                    roots += xml.getAttributeValue(null, "path")
                }
            }
        }
        assertEquals(listOf("diagnostic_exports/", "tax_exports/", "zodl_qr_images/"), roots.sorted())
    }
}
