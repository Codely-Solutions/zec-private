package co.electriccoin.zcash.ui.screen.scan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import co.electriccoin.zcash.ui.screen.redeemgift.rememberGiftGallery
import androidx.navigation.NavController
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.util.UUID

@Composable
fun ScanGenericAddressScreen(args: ScanGenericAddressArgs, controller: NavController, entry: NavBackStackEntry) {
    val vm = koinViewModel<ScanGenericAddressVM> { parametersOf(args) }
    vm.requests.Present(args.requestId, controller, entry) { visit ->
        GenericScanContent(vm, visit, entry)
    }
}

@Composable
private fun GenericScanContent(vm: ScanGenericAddressVM, visit: PickerVisit, entry: NavBackStackEntry) {
    val gallery = rememberGiftGallery(entry, rememberUpdatedState(visit.resumed), vm.gallery)
    val cameraAllowed = gallery.captureCameraDelivery()
    val cameraVisit = PickerVisit(visit.entryId) { visit.current() && cameraAllowed() }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    BackHandler { if (visit.current()) vm.onBack() }
    ScanView(
        snackbarHostState = snackbarHostState,
        onBack = { if (visit.current()) vm.onBack() },
        cameraVisitKey = visit.takeIf { visit.current() && !gallery.isPending },
        onScan = { vm.onScanned(it, cameraVisit) },
        onImageScan = {},
        onPickImage = { gallery.begin(GiftScreenOrigin(visit.entryId, visit.current)) },
        onRestoreImageHandler = gallery::captureRestoredHandler,
        onOpenSettings = {
            runCatching {
                context.startActivity(SettingsUtil.newSettingsIntent(context.packageName))
            }.onFailure {
                // This case should not really happen, as the Settings app should be available on every
                // Android device, but rather handle it.
                scope.launch {
                    snackbarHostState.showSnackbar(
                        message = context.getString(R.string.scan_settings_open_failed)
                    )
                }
            }
        },
        onScanStateChange = {},
        validationResult = state,
    )
}

@Serializable
data class ScanGenericAddressArgs(
    val requestId: String = UUID.randomUUID().toString(),
)
