package co.electriccoin.zcash.ui.screen.scan

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanImageDecodeTest {
    @Test
    fun sampleBoundsAccountForBothEdgesAndRounding() {
        assertEquals(1, qrSampleSize(1080, 2400))
        assertEquals(2, qrSampleSize(2049, 2048))
        assertEquals(4, qrSampleSize(8000, 6000))
        assertEquals(4, qrSampleSize(100, 9000))
        assertNull(qrSampleSize(0, 200))
        assertNull(qrSampleSize(100, Int.MAX_VALUE))
    }

    @Test
    fun importedPhotoKeepsTheWholeLinkAndRejectsAmbiguousInput() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val source = File.createTempFile("synthetic", ".png", app.cacheDir)
        val decode = ImageUriToQrCodeConverter()
        val image = Bitmap.createBitmap(3200, 1600, Bitmap.Config.ARGB_8888)
        val uri = Uri.fromFile(source)
        suspend fun read(): ImageToQrCodeResult {
            source.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return decode(app, uri)
        }
        try {
            source.writeText("invalid")
            assertEquals(ImageToQrCodeResult.NoCode, decode(app, uri))
            image.eraseColor(Color.WHITE)
            val link = "zcash:example?amount=0.00000057&memo=YWJj"
            image.drawCode(link, 200)
            val first = read()
            val expected = ImageToQrCodeResult.SingleCode(link)
            with(decode) {
                val sampled = requireNotNull(app.contentResolver.openInputStream(uri)).buffered().use {
                    requireNotNull(it.decodeQrBitmap()) { "Missing bitmap" }
                }
                try {
                    assertEquals(1600, sampled.width, "sample width")
                    assertEquals(800, sampled.height, "sample height")
                    val black = (100..460).any { x -> sampled.getPixel(x, 380) == Color.BLACK }
                    assertEquals(true, black, "finder pattern")
                    assertEquals(expected, sampled.luminance().decodeImage(), "sampled")
                } finally {
                    sampled.recycle()
                }
            }
            assertEquals(expected, first, "gallery")
            image.drawCode("zcash:other?amount=2", 1900)
            assertEquals(ImageToQrCodeResult.MultipleCodes, read())
            image.eraseColor(Color.BLACK)
            image.drawCode(link, 200, inverted = true)
            val first = read()
            val expected = ImageToQrCodeResult.SingleCode(link)
            with(decode) {
                val sampled = requireNotNull(app.contentResolver.openInputStream(uri)).buffered().use {
                    requireNotNull(it.decodeQrBitmap()) { "Missing bitmap" }
                }
                try {
                    assertEquals(1600, sampled.width, "sample width")
                    assertEquals(800, sampled.height, "sample height")
                    val black = (100..460).any { x -> sampled.getPixel(x, 380) == Color.BLACK }
                    assertEquals(true, black, "finder pattern")
                    assertEquals(expected, sampled.luminance().decodeImage(), "sampled")
                } finally {
                    sampled.recycle()
                }
            }
            assertEquals(expected, first, "gallery")
            image.drawCode("zcash:other?amount=2", 1900)
            assertEquals(ImageToQrCodeResult.MultipleCodes, read())
        } finally {
            image.recycle()
            source.delete()
        }
    }

    private fun Bitmap.drawCode(text: String, left: Int, inverted: Boolean = false) {
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 720, 720)
        val row = IntArray(code.width)
        for (y in 0 until code.height) {
            for (x in row.indices) row[x] = if (code[x, y] != inverted) Color.BLACK else Color.WHITE
            setPixels(row, 0, row.size, left, 400, row.size, 1)
        }
    }
}
