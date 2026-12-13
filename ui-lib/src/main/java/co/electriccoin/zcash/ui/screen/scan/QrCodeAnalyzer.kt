package co.electriccoin.zcash.ui.screen.scan

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ImageAnalysis
import co.electriccoin.zcash.ui.screen.scankeystone.view.FramePosition
import kotlin.math.ceil
import kotlin.math.floor

interface QrCodeAnalyzer : ImageAnalysis.Analyzer, AutoCloseable {
    override fun close() = Unit
}

internal fun QrCodeAnalyzer.withScanTarget(
    target: () -> FramePosition,
    sensorToView: () -> Matrix?,
    onUnavailable: () -> Unit = {},
) = ImageAnalysis.Analyzer { image ->
    val crop = sensorToView()?.let {
        target().toImageCrop(it, image.imageInfo.sensorToBufferTransformMatrix, image.cropRect)
    }
    if (crop == null) {
        image.close()
        onUnavailable()
    } else {
        image.setCropRect(crop)
        analyze(image)
    }
}

internal fun FramePosition.toImageCrop(sensorToView: Matrix, sensorToBuffer: Matrix, imageCrop: Rect): Rect? {
    val viewToSensor = Matrix()
    if (!sensorToView.invert(viewToSensor) || width <= 0 || height <= 0) return null
    val viewToBuffer = Matrix().apply { setConcat(sensorToBuffer, viewToSensor) }
    val bounds = RectF(left, top, right, bottom)
    return if (viewToBuffer.mapRect(bounds) && bounds.intersect(RectF(imageCrop))) {
        Rect(
            ceil(bounds.left).toInt(), ceil(bounds.top).toInt(),
            floor(bounds.right).toInt(), floor(bounds.bottom).toInt(),
        ).takeUnless { it.isEmpty }
    } else {
        null
    }
}
