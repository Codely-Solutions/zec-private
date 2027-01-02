package co.electriccoin.zcash.ui.common.usecase

import android.graphics.Bitmap
import android.net.Uri
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ImageUriToQrCodeConverter
import java.io.File
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SwapDepositImageTest {
    @Test
    fun savedImageKeepsInstructionsOutsideTheScannableAddress() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val share = mockk<ShareImageUseCase>(relaxed = true)
        val image = slot<Bitmap>()
        val caption = slot<String>()
        coEvery { share(capture(image), capture(caption), any(), any(), any(), any(), any()) } returns true
        val send = ShareQRUseCase(share, context)
        val address = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val picker = stringRes(R.string.swap_deposit_chooser_title)
        val text = stringRes(
            R.string.swap_to_zec_share_text, "0.12123456", "BTC", "Bitcoin", "ZEC", "0.12", "2030-01-01 12:30:00"
        )
        assertTrue(send.shareDeposit(address, text) { true })
        val card = image.captured
        assertTrue(caption.captured.contains("2030-01-01 12:30:00"))
        assertEquals(address, decode(card))
        val file = File.createTempFile("deposit", ".png", context.cacheDir)
        try {
            file.outputStream().use { assertTrue(card.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val result = ImageUriToQrCodeConverter()(context, Uri.fromFile(file))
            assertEquals(ImageToQrCodeResult.SingleCode(address), result)
        } finally {
            file.delete()
        }
        assertTrue(card.height > card.width, "The saved image has no space below the code for instructions")
        assertTrue(send(address, text, picker, "address_", isAllowed = { true }))
        val ordinary = image.captured
        assertEquals(ordinary.width, ordinary.height)
        assertTrue(Bitmap.createBitmap(card, 0, 0, ordinary.width, ordinary.height).sameAs(ordinary))
        val footer = IntArray(card.width * (card.height - ordinary.height))
        card.getPixels(footer, 0, card.width, 0, ordinary.height, card.width, card.height - ordinary.height)
        assertTrue(footer.any { it == android.graphics.Color.BLACK })
    }

    private fun decode(image: Bitmap): String {
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val source = RGBLuminanceSource(image.width, image.height, pixels)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }
}
