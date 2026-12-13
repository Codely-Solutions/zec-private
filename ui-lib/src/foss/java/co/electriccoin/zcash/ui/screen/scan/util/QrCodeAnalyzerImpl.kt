package co.electriccoin.zcash.ui.screen.scan.util

import androidx.camera.core.ImageProxy
import co.electriccoin.zcash.ui.screen.scan.QrCodeAnalyzer
import zxingcpp.BarcodeReader

class QrCodeAnalyzerImpl(
    private val onQrCodeScanned: (String) -> Unit,
    private val onEmptyFrame: () -> Unit = {},
) : QrCodeAnalyzer {
    private val barcodeReader =
        BarcodeReader(
            BarcodeReader.Options(
                formats = setOf(BarcodeReader.Format.QR_CODE),
                tryHarder = true,
                tryRotate = true,
                tryInvert = true,
                maxNumberOfSymbols = 2,
            )
        )

    override fun analyze(image: ImageProxy) {
        image.use {
            val text = barcodeReader.read(it).singleOrNull()?.text
            if (text == null) onEmptyFrame() else onQrCodeScanned(text)
        }
    }
}
