package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.screen.migration.component.MigrationFailureBottomSheet
import co.electriccoin.zcash.ui.screen.scankeystone.view.ScanKeystoneView
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Serializable
data class MigrationKeystoneScanArgs(
    val mode: MigrationMode,
    val scanId: String? = null,
    val generation: Long = -1L,
    val revision: Long = -1L,
)

@Composable
fun MigrationKeystoneScanScreen(args: MigrationKeystoneScanArgs, entryId: String) {
    val vm = koinViewModel<MigrationKeystoneScanVM> { parametersOf(args) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val validationState by vm.validationState.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val failureSheet by vm.visibleFailure.collectAsStateWithLifecycle(initialValue = null)

    LifecycleResumeEffect(vm, entryId) {
        vm.beginVisit(entryId)
        onPauseOrDispose { vm.endVisit() }
    }
    BackHandler { vm.onBack() }

    ScanKeystoneView(
        snackbarHostState = snackbarHostState,
        onBack = { vm.onBack() },
        onScan = { vm.onScanned(it) },
        onOpenSettings = {
            runCatching {
                context.startActivity(SettingsUtil.newSettingsIntent(context.packageName))
            }.onFailure {
                // This case should not really happen, as the Settings app should be available
                // on every Android device, but rather handle it.
                scope.launch {
                    snackbarHostState.showSnackbar(message = context.getString(R.string.scan_settings_open_failed))
                }
            }
        },
        onScanStateChange = {},
        validationResult = validationState,
        state = state,
    )
    MigrationFailureBottomSheet(failureSheet, keystoneSigning = true)
}
