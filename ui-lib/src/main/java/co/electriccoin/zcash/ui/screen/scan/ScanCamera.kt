package co.electriccoin.zcash.ui.screen.scan

import android.content.pm.PackageManager
import android.view.ViewGroup
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.DisposableEffect
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.R
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.isGranted
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.flow.Flow

internal const val CAMERA_TRANSLUCENT_BORDER = 0.5f

internal fun PackageManager.hasScanCamera() = hasSystemFeature(PackageManager.FEATURE_CAMERA)

@Composable
internal fun ScanImageButton(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painter,
        contentDescription = contentDescription,
        modifier =
            modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable { onClick() }
    )
}

@Composable
internal fun ScanFrame(modifier: Modifier = Modifier) {
    @Suppress("MagicNumber")
    Box(
        modifier = modifier.testTag(ScanTag.QR_FRAME)
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_scan_corner),
            tint = Color.White,
            contentDescription = null,
            modifier =
                Modifier
                    .rotate(270f)
                    .align(Alignment.TopStart),
        )
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_scan_corner),
            tint = Color.White,
            contentDescription = null,
            modifier =
                Modifier
                    .rotate(0f)
                    .align(Alignment.TopEnd),
        )
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_scan_corner),
            tint = Color.White,
            contentDescription = null,
            modifier =
                Modifier
                    .rotate(180f)
                    .align(Alignment.BottomStart),
        )
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_scan_corner),
            tint = Color.White,
            contentDescription = null,
            modifier =
                Modifier
                    .rotate(90f)
                    .align(Alignment.BottomEnd),
        )
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
internal fun ScanCameraView(
    framePosition: FramePosition,
    isTorchOn: Boolean,
    onScan: (result: String) -> Unit,
    permissionState: PermissionState,
    setScanState: (ScanScreenState) -> Unit,
    deliveries: (Flow<String?>) -> Flow<String>,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    if (!permissionState.status.isGranted) return
    var provider by remember(context) { mutableStateOf<ProcessCameraProvider?>(null) }
    LaunchedEffect(context) {
        provider = loadScanCamera(setScanState) { ProcessCameraProvider.getInstance(context).await() }
    }

    var boundPreview by remember { mutableStateOf<PreviewView?>(null) }
    provider?.let { collectedCameraProvider ->
        val contentDescription = stringResource(id = R.string.scan_preview_content_description)

        val imageAnalysis = remember {
            ImageAnalysis
                .Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
        }

        val preview = remember { Preview.Builder().build() }
        AndroidView(
            factory = { factoryContext ->
                val previewView =
                    PreviewView(factoryContext).apply {
                        this.scaleType = PreviewView.ScaleType.FILL_CENTER
                        layoutParams =
                            ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                    }
                previewView.contentDescription = contentDescription
                preview.surfaceProvider = previewView.surfaceProvider
                boundPreview = previewView
                previewView
            },
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag(ScanTag.CAMERA_VIEW)
        )

        BindScanCamera(collectedCameraProvider, lifecycleOwner, preview, imageAnalysis, isTorchOn, setScanState)

        val onFrame by rememberUpdatedState(onScan)
        val frames = imageAnalysis.qrCodeFlow(framePosition) { boundPreview?.sensorToViewTransform }
        LaunchedEffect(frames, lifecycleOwner, deliveries) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                deliveries(frames).collect { onFrame(it) }
            }
        }
    }
}

internal suspend fun loadScanCamera(
    setScanState: (ScanScreenState) -> Unit,
    load: suspend () -> ProcessCameraProvider,
): ProcessCameraProvider? = runCatchingRecoverable { load() }.getOrElse {
    currentCoroutineContext().ensureActive()
    setScanState(ScanScreenState.Failed)
    null
}

@Composable
internal fun BindScanCamera(
    provider: ProcessCameraProvider,
    owner: LifecycleOwner,
    preview: Preview,
    analysis: ImageAnalysis,
    torch: Boolean,
    setScanState: (ScanScreenState) -> Unit,
) {
    var control by remember(provider, owner, preview, analysis) { mutableStateOf<CameraControl?>(null) }
    DisposableEffect(provider, owner, preview, analysis) {
        runCatchingRecoverable {
            val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            control = camera.cameraControl
        }.onFailure { setScanState(ScanScreenState.Failed) }
        onDispose { provider.unbind(preview, analysis) }
    }
    val activeControl = control
    LaunchedEffect(owner, activeControl, torch) {
        // CameraX resets the torch when the owner stops, even if this screen stays composed.
        if (activeControl != null) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { activeControl.enableTorch(torch) }
        }
    }
}

internal fun distinctScanFrames(frames: Flow<String?>): Flow<String> = frames.distinctUntilChanged().filterNotNull()
