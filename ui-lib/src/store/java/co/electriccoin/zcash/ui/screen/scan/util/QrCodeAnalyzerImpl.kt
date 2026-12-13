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
    private val supportedImageFormat = Barcode.FORMAT_QR_CODE

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        Twig.verbose { "Mlkit image proxy: ${imageProxy.imageInfo}" }

        val mediaImage = imageProxy.image
        if (mediaImage != null) {
            val bitmap = imageProxy.toBitmap()

            val croppedBitmap = bitmap.crop(imageProxy.cropRect).rotate(imageProxy.imageInfo.rotationDegrees)

            // No rotation for cropped Bitmap
            val image = InputImage.fromBitmap(croppedBitmap, 0)

            Twig.verbose {
                "Scan result: " +
                    "Frame: ${imageProxy.cropRect}, "
                "Format: ${mediaImage.format}, " +
                    "Image width: ${mediaImage.width}, " +
                    "Image height: ${mediaImage.height}"
                "Rotation: ${imageProxy.imageInfo.rotationDegrees}"
            }

            // Configure Barcode Scanner Options
            val options =
                BarcodeScannerOptions
                    .Builder()
                    .setBarcodeFormats(supportedImageFormat)
                    // We could optionally use this to enhance scan success ratio. If it's specified, then the library
                    // will suggest zooming the camera if the barcode is too far away or too small to be detected.
                    // .setZoomSuggestionOptions()
                    .build()

            // Initialize Barcode Scanner
            val scanner = BarcodeScanning.getClient(options)

            scanner
                .process(image)
                .addOnSuccessListener { barcodes ->
                    val value = barcodes.singleOrNull()?.rawValue
                    if (value == null) {
                        onEmptyFrame()
                    } else {
                        Twig.debug { "Mlkit barcode scanned (contents not logged), length: ${value.length}" }
                        onQrCodeScanned(value)
                    }
                }.addOnFailureListener { e ->
                    Twig.error(e) { "Barcode detection failed" }
                }.addOnCompleteListener {
                    // Close the image proxy
                    imageProxy.close()
                }
        } else {
            imageProxy.close()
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
