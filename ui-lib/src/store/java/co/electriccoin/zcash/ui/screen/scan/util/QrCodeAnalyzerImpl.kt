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
        try {
            scan(imageProxy)
        } catch (error: RuntimeException) {
            imageProxy.close()
            Twig.error(error) { "Barcode detection could not start" }
            onEmptyFrame()
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            if (detector.isInitialized()) detector.value.close()
        }
    }

    private fun scan(imageProxy: ImageProxy) {
        val croppedBitmap = imageProxy.toBitmap().crop(imageProxy.cropRect).rotate(imageProxy.imageInfo.rotationDegrees)
        val image = InputImage.fromBitmap(croppedBitmap, 0)
        detector.value.process(image)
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
