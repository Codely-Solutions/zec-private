package co.electriccoin.zcash.ui.screen.scankeystone.view

import android.Manifest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.filterNotNull
import co.electriccoin.zcash.ui.screen.scan.ScanViewport
import co.electriccoin.zcash.ui.screen.scan.ScanCameraView
import co.electriccoin.zcash.ui.screen.scan.ScanImageButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.SmallTopAppBar
import co.electriccoin.zcash.ui.design.component.TopAppBarBackNavigation
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiLinearProgressIndicator
import co.electriccoin.zcash.ui.design.component.ZashiLinearProgressIndicatorDefaults
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.scan.ScanScreenState
import co.electriccoin.zcash.ui.screen.scan.ScanTag
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.e2e.E2eKeystoneQrFrameSource
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale

@OptIn(ExperimentalPermissionsApi::class)
@Composable
@Suppress("LongParameterList", "UnusedMaterial3ScaffoldPaddingParameter", "LongMethod")
fun ScanKeystoneView(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onScan: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onScanStateChange: (ScanScreenState) -> Unit,
    validationResult: ScanValidationState,
    state: ScanKeystoneState,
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

    val (scanState, setScanState) =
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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { _ ->
        Box {
            ScanMainContent(
                state = state,
                validationResult = validationResult,
                onScan = onScan,
                onOpenSettings = onOpenSettings,
                onBack = onBack,
                onScanStateChange = onScanStateChange,
                permissionState = permissionState,
                scanState = scanState,
                setScanState = setScanState,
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
fun ScanBottomItems(
    state: ScanKeystoneState,
    validationResult: ScanValidationState,
    scanState: ScanScreenState,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        var failureText: String? = null

        if (validationResult == ScanValidationState.INVALID) {
            failureText = stringResource(R.string.scan_keystone_failure)
        }

        // Check permission request result, if any
        failureText =
            when (scanState) {
                ScanScreenState.Permission -> {
                    stringResource(
                        id = R.string.scan_keystone_state_permission,
                        stringResource(id = R.string.app_name)
                    )
                }

                ScanScreenState.Failed -> {
                    stringResource(id = R.string.scan_keystone_state_failed)
                }

                ScanScreenState.Scanning -> {
                    failureText
                }
            }

        Text(
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            text = state.message.getValue(),
            style = ZashiTypography.textXl,
            fontWeight = FontWeight.SemiBold
        )

        Spacer(modifier = Modifier.height(32.dp))

        if (failureText != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(painter = painterResource(R.drawable.ic_scan_info), contentDescription = failureText)
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = failureText,
                    style = ZashiTypography.textXs,
                    color = ZashiColors.Text.textPrimary,
                    fontWeight = FontWeight.Medium,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(ScanTag.FAILED_TEXT_STATE)
                )
            }

            Spacer(modifier = Modifier.height(28.dp))
        } else {
            Spacer(modifier = Modifier.height(4.dp))
        }

        when (scanState) {
            ScanScreenState.Scanning, ScanScreenState.Failed -> {
                ZashiButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onBack,
                    text = stringResource(id = co.electriccoin.zcash.ui.design.R.string.general_cancel)
                )
            }

            ScanScreenState.Permission -> {
                ZashiButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenSettings,
                    text = stringResource(id = R.string.scan_openSettings)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Spacer(modifier = Modifier.windowInsetsBottomHeight(WindowInsets.systemBars))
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
    state: ScanKeystoneState,
    validationResult: ScanValidationState,
    onScan: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onScanStateChange: (ScanScreenState) -> Unit,
    permissionState: PermissionState,
    scanState: ScanScreenState,
    setScanState: (ScanScreenState) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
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

    val (isTorchOn, setIsTorchOn) = rememberSaveable { mutableStateOf(false) }

    onScanStateChange(scanState)
    val scanning = scanState == ScanScreenState.Scanning
    ScanViewport(
        modifier = modifier,
        inset = 66.dp,
        scanning = scanning,
        camera = { framePosition ->
            if (!LocalInspectionMode.current) {
                if (E2eKeystoneQrFrameSource.isEnabled(LocalContext.current)) {
                    E2eKeystoneQrFrameSource.Compose(onScan = onScan)
                } else {
                    ScanCameraView(
                        framePosition = framePosition,
                        isTorchOn = isTorchOn,
                        onScan = onScan,
                        permissionState = permissionState,
                        deliveries = { frames -> frames.filterNotNull().withVisibleFrameRetries() },
                        setScanState = setScanState,
                    )
                }
            }
        },
    ) {
        if (scanning) {
            Row(
                modifier =
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                if (state.progress != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "${state.progress}%",
                            style = ZashiTypography.textMd,
                            fontWeight = FontWeight.SemiBold,
                            color = ZashiColors.Text.textPrimary
                        )

                        Spacer(Modifier.height(8.dp))

                        ZashiLinearProgressIndicator(
                            modifier = Modifier.padding(horizontal = 100.dp),
                            progress = state.progress / 100f,
                            size = ZashiLinearProgressIndicatorDefaults.keystoneSize(),
                            colors = ZashiLinearProgressIndicatorDefaults.keystoneColors()
                        )
                    }
                }
            }

            Row(
                modifier =
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                ScanImageButton(
                    painter =
                        if (isTorchOn) {
                            painterResource(R.drawable.ic_scan_torch_off)
                        } else {
                            painterResource(R.drawable.ic_scan_torch)
                        },
                    contentDescription = stringResource(id = R.string.scan_keystone_torch_content_description),
                    onClick = {
                        setIsTorchOn(!isTorchOn)
                    }
                )
            }
        }
        ScanBottomItems(
            state = state,
            validationResult = validationResult,
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            scanState = scanState,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 24.dp
                    )
        )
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
            ScanKeystoneView(
                snackbarHostState = SnackbarHostState(),
                onBack = {},
                onScan = {},
                onOpenSettings = {},
                onScanStateChange = {},
                validationResult = ScanValidationState.INVALID,
                state =
                    ScanKeystoneState(
                        message = stringRes("Message"),
                        progress = null,
                    )
            )
        }
    }

@PreviewScreens
@Composable
private fun ScanProgressPreview() =
    ZcashTheme {
        Surface(
            color = Color.Blue,
            shape = RectangleShape,
        ) {
            ScanKeystoneView(
                snackbarHostState = SnackbarHostState(),
                onBack = {},
                onScan = {},
                onOpenSettings = {},
                onScanStateChange = {},
                validationResult = ScanValidationState.INVALID,
                state =
                    ScanKeystoneState(
                        message = stringRes("Message"),
                        progress = 50
                    )
            )
        }
    }
