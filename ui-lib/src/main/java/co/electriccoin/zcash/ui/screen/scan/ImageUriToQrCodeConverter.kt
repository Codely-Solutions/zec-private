package co.electriccoin.zcash.ui.screen.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import java.io.BufferedInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed class ImageToQrCodeResult {
    data class SingleCode(
        val text: String
    ) : ImageToQrCodeResult()

    data object MultipleCodes : ImageToQrCodeResult()

    data object NoCode : ImageToQrCodeResult()
}

class ImageUriToQrCodeConverter {
    suspend operator fun invoke(
        context: Context,
        uri: Uri
    ): ImageToQrCodeResult =
        withContext(Dispatchers.IO) {
            runCatchingWhileActive {
                val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                    stream.buffered().decodeQrBitmap()
                } ?: return@withContext ImageToQrCodeResult.NoCode
                val input = try {
                    bitmap.luminance()
                } finally {
                    bitmap.recycle()
                }
                input.decodeImage()
            }.getOrDefault(ImageToQrCodeResult.NoCode)
        }

    internal fun BufferedInputStream.decodeQrBitmap(): Bitmap? {
        // Use the same stream for bounds and pixels. A second provider read may return another image.
        mark(MAX_HEADER_BYTES)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(this, null, options)
        options.inSampleSize = qrSampleSize(options.outWidth, options.outHeight) ?: return null
        reset()
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeStream(this, null, options)
    }

    // A light code on a dark background may sit beside an ordinary payment code.
    internal fun LuminanceSource.decodeImage(): ImageToQrCodeResult {
        val normal = readCodes()
        if (normal.size > 1) return ImageToQrCodeResult.MultipleCodes
        val inverted = invert().readCodes()
        return when (normal.size + inverted.size) {
            0 -> ImageToQrCodeResult.NoCode
            1 -> ImageToQrCodeResult.SingleCode((normal.firstOrNull() ?: inverted.first()).text)
            else -> ImageToQrCodeResult.MultipleCodes
        }
    }

    private fun LuminanceSource.readCodes() =
        try {
            QRCodeMultiReader().decodeMultiple(BinaryBitmap(HybridBinarizer(this)))
        } catch (_: NotFoundException) {
            emptyArray<com.google.zxing.Result>()
        }

    internal fun Bitmap.luminance(): LuminanceSource {
        check(qrSampleSize(width, height) == 1)
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return RGBLuminanceSource(width, height, pixels)
    }
}

private const val MAX_HEADER_BYTES = 2 * 1024 * 1024
private const val MAX_QR_PIXELS = 4L * 1024 * 1024
private const val MAX_QR_EDGE = 4096
private const val MAX_SOURCE_EDGE = 32768

internal fun qrSampleSize(width: Int, height: Int): Int? {
    if (width !in 1..MAX_SOURCE_EDGE || height !in 1..MAX_SOURCE_EDGE) return null
    var sample = 1
    fun edge(value: Int) = (value + sample - 1) / sample
    while (edge(maxOf(width, height)) > MAX_QR_EDGE || edge(width).toLong() * edge(height) > MAX_QR_PIXELS) {
        sample *= 2
    }
    return sample
}
