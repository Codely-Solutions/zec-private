package co.electriccoin.zcash.ui.screen.scan.util

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.screen.scan.QrCodeAnalyzer
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage

class QrCodeAnalyzerImpl(
    private val onQrCodeScanned: (String) -> Unit,
    private val onEmptyFrame: () -> Unit = {},
) : QrCodeAnalyzer {
    private val detector = lazy {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    }
    private var closed = false

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        Twig.verbose { "Mlkit image proxy: ${imageProxy.imageInfo}" }

        if (closed || imageProxy.image == null) {
            imageProxy.close()
            return
        }
        scan(imageProxy)
    }

    override fun close() {
        if (!closed) {
            closed = true
            if (detector.isInitialized()) detector.value.close()
        }
    }

    private fun scan(imageProxy: ImageProxy) {
        val task = startDetection(imageProxy) ?: return
        task
            .addOnCompleteListener { imageProxy.close() }
            .addOnSuccessListener { barcodes ->
                if (closed) return@addOnSuccessListener
                val value = barcodes.singleOrNull()?.rawValue
                if (value == null) {
                    onEmptyFrame()
                } else {
                    Twig.debug { "Mlkit barcode scanned (contents not logged), length: ${value.length}" }
                    onQrCodeScanned(value)
                }
            }.addOnFailureListener { error ->
                Twig.error(error) { "Barcode detection failed" }
            }
    }

    @Suppress("TooGenericExceptionCaught") // Release the frame after any synchronous camera or detector failure.
    private fun startDetection(imageProxy: ImageProxy) =
        try {
            val bitmap = imageProxy.toBitmap().crop(imageProxy.cropRect).rotate(imageProxy.imageInfo.rotationDegrees)
            detector.value.process(InputImage.fromBitmap(bitmap, 0))
        } catch (error: RuntimeException) {
            imageProxy.close()
            Twig.error(error) { "Barcode detection could not start" }
            onEmptyFrame()
            null
        }
}

private fun Bitmap.rotate(rotationDegrees: Int): Bitmap {
    // Rotate the matrix by the specified degrees
    val matrix =
        Matrix().also {
            it.postRotate(rotationDegrees.toFloat())
        }
    return Bitmap.createBitmap(
        // source
        this,
        // x
        0,
        // y
        0,
        // width
        width,
        // height
        height,
        // matrix
        matrix,
        // filter (Filter for better quality)
        true
    )
}

private fun Bitmap.crop(rect: Rect): Bitmap =
    Bitmap.createBitmap(this, rect.left, rect.top, rect.width(), rect.height())
