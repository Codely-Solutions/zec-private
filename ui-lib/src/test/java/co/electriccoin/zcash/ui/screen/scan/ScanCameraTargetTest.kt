package co.electriccoin.zcash.ui.screen.scan

import android.graphics.Matrix
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.camera.core.CameraControl
import android.graphics.Rect
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import io.mockk.every
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.core.Preview
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.CameraSelector
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import kotlin.test.assertFailsWith
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanCameraTargetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun providerFailureOffersFallbackWhileCancellationPropagates() = runTest {
        val states = mutableListOf<ScanScreenState>()
        assertNull(loadScanCamera({ states += it }) { throw IllegalStateException() })
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            loadScanCamera({ states += it }) { throw kotlinx.coroutines.CancellationException() }
        }
        assertEquals(listOf(ScanScreenState.Failed), states)
    }

    @Test
    fun leavingTheScannerReleasesOnlyItsOwnUseCases() {
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val control = mockk<CameraControl>(relaxed = true)
        every {
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, any<Preview>(), any<ImageAnalysis>())
        } returns mockk { every { cameraControl } returns control }
        val preview = mockk<Preview>()
        val analysis = mockk<ImageAnalysis>()
        val visible = mutableStateOf(true)
        compose.setContent {
            if (visible.value) BindScanCamera(provider, owner, preview, analysis, true) { error("unexpected failure") }
        }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle { verify(exactly = 1) { control.enableTorch(true) } }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle { verify(exactly = 2) { control.enableTorch(true) } }
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        verify(exactly = 1) { provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis) }
        verify(exactly = 1) { provider.unbind(preview, analysis) }
        verify(exactly = 0) { provider.unbindAll() }
    }

    @Test
    fun stationaryPaymentCodeNeedsToLeaveTheFrameBeforeRepeating() = runTest {
        val frames = flowOf("a", "a", null, "a", "b", "b")
        assertEquals(listOf("a", "a", "b"), distinctScanFrames(frames).toList())
    }

    @Test
    fun paymentCameraWaitsForAnAccountBeforeConsumingAStationaryCode() {
        assertEquals(false, ScanFlow.SEND.readyForCamera(null))
        assertEquals(true, ScanFlow.SEND.readyForCamera(mockk()))
        assertEquals(true, ScanFlow.ADDRESS_BOOK.readyForCamera(null))
        assertEquals(false, ScanFlow.HOMEPAGE.readyForCamera(null))
        assertEquals(true, ScanFlow.HOMEPAGE.readyForCamera(mockk()))
    }

    @Test
    fun mapsARotatedPreviewTargetIntoTheAnalysisBuffer() {
        val sensorToView = Matrix().apply {
            setValues(floatArrayOf(0f, -2f, 400f, 2f, 0f, 0f, 0f, 0f, 1f))
        }
        val sensorToBuffer = Matrix().apply { setScale(0.5f, 0.5f) }
        val target = FramePosition(100f, 40f, 300f, 280f)

        assertEquals(Rect(20, 25, 70, 60), target.toImageCrop(sensorToView, sensorToBuffer, Rect(20, 0, 100, 60)))
    }

    @Test
    fun refusesEmptyAndOutOfFrameTargets() {
        val imageCrop = Rect(0, 0, 100, 100)
        val collapsed = Matrix().apply { setScale(0f, 0f) }

        assertNull(FramePosition(10f, 10f, 20f, 20f).toImageCrop(collapsed, Matrix(), imageCrop))
        assertNull(FramePosition(0f, 0f, 0f, 0f).toImageCrop(Matrix(), Matrix(), imageCrop))
        assertNull(FramePosition(100f, 50f, 110f, 80f).toImageCrop(Matrix(), Matrix(), imageCrop))
    }

    @Test
    fun closesUnmappedFramesAndOnlyHandsTheDecoderTheCurrentTarget() {
        val decoder = mockk<QrCodeAnalyzer>(relaxed = true)
        val frame = mockk<ImageProxy>(relaxed = true) {
            every { cropRect } returns Rect(0, 0, 100, 100)
            every { imageInfo } returns mockk<ImageInfo> {
                every { sensorToBufferTransformMatrix } returns Matrix()
            }
        }
        var transform: Matrix? = null
        var target = FramePosition(0f, 0f, 0f, 0f)
        var skipped = 0
        val analyzer = decoder.withScanTarget({ target }, { transform }) { skipped++ }

        analyzer.analyze(frame)
        verify(exactly = 1) { frame.close() }
        verify(exactly = 0) { decoder.analyze(any()) }
        assertEquals(1, skipped)

        transform = Matrix()
        target = FramePosition(10.8f, 20.1f, 30.9f, 40.7f)
        analyzer.analyze(frame)
        verify(exactly = 1) { frame.setCropRect(Rect(11, 21, 30, 40)) }
        verify(exactly = 1) { decoder.analyze(frame) }
    }
}
