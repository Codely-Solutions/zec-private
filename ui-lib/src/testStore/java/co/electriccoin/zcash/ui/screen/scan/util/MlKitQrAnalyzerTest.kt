package co.electriccoin.zcash.ui.screen.scan.util

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.Image
import android.os.Looper
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@androidx.annotation.OptIn(ExperimentalGetImage::class)
class MlKitQrAnalyzerTest {
    private val detector = mockk<BarcodeScanner>(relaxed = true)
    private val inputImage = mockk<InputImage>()

    @BeforeTest
    fun useTestDetector() {
        mockkStatic(BarcodeScanning::class)
        every { BarcodeScanning.getClient(any<BarcodeScannerOptions>()) } returns detector
        mockkStatic(InputImage::class)
        every { InputImage.fromBitmap(any<Bitmap>(), 0) } returns inputImage
    }

    @AfterTest
    fun resetTestDetector() {
        unmockkStatic(InputImage::class)
        unmockkStatic(BarcodeScanning::class)
    }

    @Test
    fun reusesOneDetectorAndClosesItWhenScanningEnds() {
        val first = TaskCompletionSource<MutableList<Barcode>>()
        val second = TaskCompletionSource<MutableList<Barcode>>()
        every { detector.process(inputImage) } returnsMany listOf(first.task, second.task)
        val firstFrame = cameraFrame()
        val secondFrame = cameraFrame()
        val codes = mutableListOf<String>()
        val analyzer = QrCodeAnalyzerImpl(onQrCodeScanned = { codes += it })
        val barcode = mockk<Barcode> { every { rawValue } returns "test-qr" }

        analyzer.analyze(firstFrame)
        verify(exactly = 0) { firstFrame.close() }
        first.setResult(mutableListOf(barcode))
        shadowOf(Looper.getMainLooper()).idle()

        analyzer.analyze(secondFrame)
        analyzer.close()
        analyzer.close()
        second.setResult(mutableListOf(barcode))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("test-qr"), codes)
        verify(exactly = 1) { BarcodeScanning.getClient(any<BarcodeScannerOptions>()) }
        verify(exactly = 1) { detector.close() }
        verify(exactly = 1) { firstFrame.close() }
        verify(exactly = 1) { secondFrame.close() }
    }

    @Test
    fun releasesAFrameWhenDetectionCannotStart() {
        every { detector.process(inputImage) } throws IllegalStateException("Synthetic start failure")
        val frame = cameraFrame()
        var missedFrames = 0
        val analyzer = QrCodeAnalyzerImpl(onQrCodeScanned = {}, onEmptyFrame = { missedFrames++ })

        analyzer.analyze(frame)

        assertEquals(1, missedFrames)
        verify(exactly = 1) { detector.process(inputImage) }
        verify(exactly = 1) { frame.close() }
        verify(exactly = 0) { detector.close() }
        analyzer.close()
        verify(exactly = 1) { detector.close() }
    }

    private fun cameraFrame() = mockk<ImageProxy>(relaxed = true) {
        every { image } returns mockk<Image>()
        every { imageInfo } returns mockk<ImageInfo> { every { rotationDegrees } returns 0 }
        every { toBitmap() } returns Bitmap.createBitmap(FRAME_SIZE, FRAME_SIZE, Bitmap.Config.ARGB_8888)
        every { cropRect } returns Rect(0, 0, FRAME_SIZE, FRAME_SIZE)
    }

    private companion object {
        const val FRAME_SIZE = 24
    }
}
