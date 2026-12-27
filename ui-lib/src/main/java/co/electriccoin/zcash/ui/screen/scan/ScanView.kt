package co.electriccoin.zcash.ui.screen.scan

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.constraintlayout.compose.Dimension
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.SmallTopAppBar
import co.electriccoin.zcash.ui.design.component.TopAppBarBackNavigation
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@OptIn(ExperimentalPermissionsApi::class)
@Composable
@Suppress("LongParameterList", "UnusedMaterial3ScaffoldPaddingParameter", "LongMethod")
fun ScanView(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onScan: (String) -> Unit,
    onImageScan: (ImageToQrCodeResult) -> Unit,
    onOpenSettings: () -> Unit,
    onScanStateChange: (ScanScreenState) -> Unit,
    validationResult: ScanValidationState,
    onPaste: (() -> Unit)? = null,
    invalidQrText: String? = null,
    infoText: String? = null,
    cameraVisitKey: Any? = Unit,
    cameraAvailable: Boolean = true,
    onPickImage: (() -> ((ImageToQrCodeResult?) -> Unit)?)? = null,
    onRestoreImageHandler: () -> ((ImageToQrCodeResult?) -> Unit)? = { null },
) = ZcashTheme(appearanceMode = AppearanceMode.DARK) {
    // forces dark theme for this screen
    val permissionState =
        if (LocalInspectionMode.current) {
            remember {
                object : PermissionState {
                    override val permission = Manifest.permission.CAMERA
                    override val status = PermissionStatus.Granted

                    override fun launchPermissionRequest() = Unit
                }
            }
        } else {
            rememberPermissionState(
                Manifest.permission.CAMERA
            )
        }

    val (cameraState, setScanState) =
        if (LocalInspectionMode.current) {
            remember {
                mutableStateOf(ScanScreenState.Scanning)
            }
        } else {
            rememberSaveable {
                mutableStateOf(
                    if (permissionState.status.isGranted) {
                        ScanScreenState.Scanning
                    } else {
                        ScanScreenState.Permission
                    }
                )
            }
        }

    val scanState = if (cameraAvailable) cameraState else ScanScreenState.Failed
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { _ ->
        Box {
            ScanMainContent(
                validationResult = validationResult,
                onScan = onScan,
                onImageScan = onImageScan,
                onPickImage = onPickImage,
                onRestoreImageHandler = onRestoreImageHandler,
                onOpenSettings = onOpenSettings,
                onBack = onBack,
                onScanStateChange = onScanStateChange,
                onPaste = onPaste,
                invalidQrText = invalidQrText,
                infoText = infoText,
                permissionState = permissionState,
                cameraAvailable = cameraAvailable,
                scanState = scanState,
                setScanState = setScanState,
                cameraVisitKey = cameraVisitKey,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            if (scanState != ScanScreenState.Scanning) {
                                ZcashTheme.colors.cameraDisabledBackgroundColor
                            } else {
                                Color.Black
                            }
                        )
                // Intentionally omitting paddingValues to have edge to edge design
            )

            ScanTopAppBar(
                onBack = onBack,
                showBack = scanState != ScanScreenState.Scanning,
            )
        }
    }
}

@Composable
private fun ScanTopAppBar(
    onBack: () -> Unit,
    showBack: Boolean
) {
    SmallTopAppBar(
        navigationAction = {
            if (showBack) {
                TopAppBarBackNavigation(
                    backText = stringResource(id = R.string.general_back).uppercase(),
                    backContentDescriptionText = stringResource(R.string.general_back),
                    onBack = onBack
                )
            }
        },
        colors = ZcashTheme.colors.transparentTopAppBarColors,
    )
}

@OptIn(ExperimentalPermissionsApi::class)
@Suppress(
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "MagicNumber",
    "DestructuringDeclarationWithTooManyEntries"
)
@Composable
private fun ScanMainContent(
    validationResult: ScanValidationState,
    onScan: (String) -> Unit,
    onImageScan: (ImageToQrCodeResult) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onScanStateChange: (ScanScreenState) -> Unit,
    onPaste: (() -> Unit)?,
    invalidQrText: String?,
    infoText: String?,
    permissionState: PermissionState,
    cameraAvailable: Boolean,
    scanState: ScanScreenState,
    setScanState: (ScanScreenState) -> Unit,
    cameraVisitKey: Any?,
    modifier: Modifier = Modifier,
    onPickImage: (() -> ((ImageToQrCodeResult?) -> Unit)?)?,
    onRestoreImageHandler: () -> ((ImageToQrCodeResult?) -> Unit)?,
) {
    when {
        !cameraAvailable -> Unit
        (!permissionState.status.isGranted) -> {
            setScanState(ScanScreenState.Permission)
            if (permissionState.status.shouldShowRationale) {
                // Keep dark screen with a link to the app settings - user denied the permission previously
            } else {
                LaunchedEffect(key1 = true) {
                    permissionState.launchPermissionRequest()
                }
            }
        }

        (scanState == ScanScreenState.Failed) -> {
            // Keep current state
        }

        (permissionState.status.isGranted) -> {
            if (scanState != ScanScreenState.Scanning) {
                setScanState(ScanScreenState.Scanning)
            }
        }
    }

    val density = LocalDensity.current

    val decreaseCutoutSizeByPx = with(density) { 3.dp.toPx() }

    // Calculate the best frame size for the current device screen
    var scanFrameLayoutSize by remember { mutableStateOf<IntSize?>(null) }
    var scanFrameLayoutSizeWindow by remember { mutableStateOf<IntSize?>(null) }

    val (isTorchOn, setIsTorchOn) = rememberSaveable { mutableStateOf(false) }

    val convertImageUriToQrCode by remember { mutableStateOf(ImageUriToQrCodeConverter()) }

    val scope = rememberCoroutineScope()

    val context = LocalContext.current

    val imageHandler = remember { mutableStateOf<((ImageToQrCodeResult?) -> Unit)?>(null) }
    val galleryLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent(),
            onResult = { uri ->
                val handler = imageHandler.value ?: onRestoreImageHandler()
                imageHandler.value = null
                when {
                    handler != null && uri != null -> scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        deliverDecodedImage(handler) { convertImageUriToQrCode(context = context, uri = uri) }
                    }
                    handler != null -> handler(null)
                    uri != null -> scope.launch {
                        onImageScan(convertImageUriToQrCode(context = context, uri = uri))
                    }
                    else -> Unit
                }
            }
        )

    val openGallery: () -> Unit = {
        val handler = onPickImage?.invoke()
        if (onPickImage == null || handler != null) {
            launchGalleryPicker(imageHandler, handler, { galleryLauncher.launch("image/*") }) {
                android.widget.Toast.makeText(
                    context,
                    R.string.gallery_unavailable,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    ConstraintLayout(modifier = modifier) {
        val cutoutWidth by remember {
            derivedStateOf {
                (scanFrameLayoutSize?.width ?: 0) - decreaseCutoutSizeByPx
            }
        }
        val cutoutHeight by remember {
            derivedStateOf {
                (scanFrameLayoutSize?.height ?: 0) - decreaseCutoutSizeByPx
            }
        }

        val layoutX by remember {
            derivedStateOf {
                val windowWidth = scanFrameLayoutSizeWindow?.width ?: 0

                windowWidth / 2 - cutoutWidth / 2
            }
        }
        val layoutY by remember {
            derivedStateOf {
                val windowHeight = scanFrameLayoutSizeWindow?.height ?: 0

                windowHeight / 2 - cutoutHeight / 2
            }
        }

        val framePosition =
            FramePosition(
                left = layoutX,
                top = layoutY,
                right = layoutX + cutoutWidth,
                bottom = layoutY + cutoutHeight,
            )

        val (frame, frameWindow, bottomItems, topAnchor) = createRefs()

        when (scanState) {
            ScanScreenState.Permission -> {
                // Keep initial ui state
                onScanStateChange(ScanScreenState.Permission)
            }

            ScanScreenState.Scanning -> {
                onScanStateChange(ScanScreenState.Scanning)

                if (!LocalInspectionMode.current && cameraVisitKey != null) {
                    key(cameraVisitKey) {
                        ScanCameraView(
                            framePosition = framePosition,
                            isTorchOn = isTorchOn,
                            onScan = onScan,
                            permissionState = permissionState,
                            deliveries = ::distinctScanFrames,
                            setScanState = setScanState,
                        )
                    }
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    clipPath(
                        clipOp = ClipOp.Difference,
                        path =
                            Path().apply {
                                addRoundRect(
                                    roundRect =
                                        RoundRect(
                                            left = framePosition.left,
                                            top = framePosition.top,
                                            right = framePosition.right,
                                            bottom = framePosition.bottom,
                                            topLeftCornerRadius = CornerRadius(24.dp.toPx()),
                                            topRightCornerRadius = CornerRadius(24.dp.toPx()),
                                            bottomRightCornerRadius = CornerRadius(24.dp.toPx()),
                                            bottomLeftCornerRadius = CornerRadius(24.dp.toPx()),
                                        )
                                )
                            }
                    ) {
                        drawRect(Color.Black.copy(alpha = CAMERA_TRANSLUCENT_BORDER))
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .offset(
                                x = 0.dp,
                                y = with(density) { framePosition.bottom.toDp() }
                            ).padding(top = 36.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    ScanImageButton(
                        painter = painterResource(R.drawable.ic_scan_gallery),
                        contentDescription = stringResource(id = R.string.gallery_content_description),
                        onClick = openGallery,
                    )

                    Spacer(modifier = Modifier.width(16.dp))

                    ScanImageButton(
                        painter =
                            if (isTorchOn) {
                                painterResource(R.drawable.ic_scan_torch_off)
                            } else {
                                painterResource(R.drawable.ic_scan_torch)
                            },
                        contentDescription = stringResource(id = R.string.scan_torch_content_description),
                        onClick = {
                            setIsTorchOn(!isTorchOn)
                        }
                    )
                }
            }

            ScanScreenState.Failed -> {
                onScanStateChange(ScanScreenState.Failed)
            }
        }

        Box(
            modifier =
                Modifier
                    .constrainAs(frameWindow) {
                        top.linkTo(parent.top)
                        start.linkTo(parent.start)
                        end.linkTo(parent.end)
                        bottom.linkTo(bottomItems.top)
                        width = Dimension.matchParent
                        height = Dimension.fillToConstraints
                    }.onSizeChanged {
                        scanFrameLayoutSizeWindow = it
                    }
        )

        if (cameraAvailable) Box(
            modifier =
                Modifier
                    .constrainAs(frame) {
                        top.linkTo(parent.top)
                        start.linkTo(parent.start, 78.dp)
                        end.linkTo(parent.end, 78.dp)
                        bottom.linkTo(bottomItems.top)
                        this.height = Dimension.ratio("1:1.08") // height is 8% larger than width
                        width = Dimension.fillToConstraints
                    }.onSizeChanged {
                        scanFrameLayoutSize = it
                    },
            contentAlignment = Alignment.Center
        ) {
            ScanFrame(modifier = Modifier.fillMaxSize())
        }

        Spacer(
            modifier =
                Modifier
                    .fillMaxHeight(.285f)
                    .constrainAs(topAnchor) {
                        top.linkTo(parent.top)
                    },
        )

        Box(
            modifier =
                Modifier
                    .constrainAs(bottomItems) { bottom.linkTo(parent.bottom) }
        ) {
            ScanBottomItems(
                validationResult = validationResult,
                onBack = onBack,
                onOpenSettings = onOpenSettings,
                scanState = scanState,
                onPaste = onPaste,
                onImport = openGallery.takeIf { onPickImage != null && scanState != ScanScreenState.Scanning },
                cameraAvailable = cameraAvailable,
                invalidQrText = invalidQrText,
                infoText = infoText,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 24.dp
                        )
            )
        }
    }
}

@PreviewScreens
@Composable
private fun ScanPreview() =
    ZcashTheme {
        Surface(
            color = Color.Blue,
            shape = RectangleShape,
        ) {
            ScanView(
                snackbarHostState = SnackbarHostState(),
                onBack = {},
                onScan = {},
                onImageScan = {},
                onOpenSettings = {},
                onScanStateChange = {},
                validationResult = ScanValidationState.INVALID,
            )
        }
    }
