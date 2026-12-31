package co.electriccoin.zcash.ui.screen.scan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

private const val MIN_CAMERA_FRACTION = 1f / 3f
private const val FRAME_ASPECT = 1f / 1.08f

/** Measure the controls first. The camera and overlay use the same centered target in the remaining space. */
@Composable
internal fun ScanViewport(
    modifier: Modifier,
    inset: Dp,
    scanning: Boolean,
    camera: @Composable (FramePosition) -> Unit,
    controls: @Composable () -> Unit,
) {
    var window by remember { mutableStateOf(IntSize.Zero) }
    var frame by remember { mutableStateOf(IntSize.Zero) }
    val border = with(LocalDensity.current) { 3.dp.toPx() }
    val width = (frame.width - border).coerceAtLeast(0f)
    val height = (frame.height - border).coerceAtLeast(0f)
    val x = (window.width - width) / 2
    val y = (window.height - height) / 2
    val target = FramePosition(x, y, x + width, y + height)
    BoxWithConstraints(modifier) {
        if (scanning) {
            camera(target)
            Canvas(Modifier.fillMaxSize()) {
                val cutout = Path().apply {
                    val rect = androidx.compose.ui.geometry.Rect(target.left, target.top, target.right, target.bottom)
                    addRoundRect(RoundRect(rect, CornerRadius(24.dp.toPx())))
                }
                clipPath(cutout, ClipOp.Difference) {
                    drawRect(Color.Black.copy(alpha = CAMERA_TRANSLUCENT_BORDER))
                }
            }
        }
        val limit = if (scanning) maxHeight - minOf(112.dp, maxHeight * MIN_CAMERA_FRACTION) else maxHeight
        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).onSizeChanged { window = it },
                contentAlignment = Alignment.Center,
            ) {
                if (scanning) {
                    ScanFrame(
                        Modifier.padding(horizontal = inset, vertical = 8.dp)
                            .aspectRatio(FRAME_ASPECT).onSizeChanged { frame = it }
                    )
                }
            }
            Column(Modifier.heightIn(max = limit).verticalScroll(rememberScrollState())) {
                controls()
            }
        }
    }
}
