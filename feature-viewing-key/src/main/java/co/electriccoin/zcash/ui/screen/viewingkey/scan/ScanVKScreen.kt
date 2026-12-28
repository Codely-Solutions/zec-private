package co.electriccoin.zcash.ui.screen.viewingkey.scan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import org.koin.compose.koinInject
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationBottomSheet
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.screen.scan.ScanView
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun ScanVKScreen(entryId: String) {
    SecureScreen()
    val vm = koinViewModel<ScanVKVM> { parametersOf(entryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val invalidQrSheet by vm.invalidQrSheet.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val openSettingsFailed = state.openSettingsFailed.getValue()
    val access = koinInject<AppAccessSession>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gallery = vm.gallery
    val cameraAllowed = gallery.cameraPermission()
    val consume: (ImageToQrCodeResult, () -> Boolean) -> kotlinx.coroutines.Job = { image, permits ->
        scope.launch {
            lifecycle.withResumed { if (permits()) vm.onImageScanned(image) else null }?.join()
        }
    }
    BackHandler { state.onBack() }
    ScanView(
        snackbarHostState = snackbarHostState,
        onBack = state.onBack,
        cameraVisitKey = vm.takeUnless { gallery.pending },
        onScan = { vm.onScanned(it, cameraAllowed) },
        onImageScan = {},
        onRestoreImageHandler = { gallery.restore(consume) },
        onPickImage = {
            val permits = access.capture()
            if (permits != null && vm.canPickImage) gallery.begin(permits, consume) else null
        },
        onOpenSettings = {
            runCatching {
                context.startActivity(SettingsUtil.newSettingsIntent(context.packageName))
            }.onFailure {
                scope.launch {
                    snackbarHostState.showSnackbar(message = openSettingsFailed)
                }
            }
        },
        onScanStateChange = {},
        validationResult = state.validation,
        invalidQrText = state.invalidQrText.getValue(),
        infoText = state.infoText.getValue(),
    )
    ZashiConfirmationBottomSheet(invalidQrSheet)
}

/** The camera scanner for a full viewing key QR code. */
@Serializable
internal data object ScanVKArgs
