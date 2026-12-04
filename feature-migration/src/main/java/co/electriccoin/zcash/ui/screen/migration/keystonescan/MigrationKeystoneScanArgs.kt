package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.component.MigrationUnavailable
import co.electriccoin.zcash.ui.screen.migration.component.MigrationFailureBottomSheet
import co.electriccoin.zcash.ui.screen.scankeystone.view.ScanKeystoneView
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import co.electriccoin.zcash.ui.design.R as DesignR

@Serializable
data class MigrationKeystoneScanArgs(
    val mode: MigrationMode,
    val accountKeyId: String? = null,
)

@Composable
fun MigrationKeystoneScanScreen(args: MigrationKeystoneScanArgs, sourceEntryId: String) {
    val vm = koinViewModel<MigrationKeystoneScanVM> { parametersOf(args, sourceEntryId) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val readiness by vm.isScanReady.collectAsStateWithLifecycle()
    val activeEntry by vm.activeEntry.collectAsStateWithLifecycle()
    val scanVisit = activeEntry?.takeIf { it.id == sourceEntryId && it.hostResumed }
    if (readiness != true) {
        val returnHome = { vm.onBack(scanVisit, returnHome = true) }
        BackHandler(onBack = returnHome)
        if (readiness == null) {
            CircularScreenProgressIndicator()
        } else {
            MigrationUnavailable(
                message = stringRes(DesignR.string.migrationScheduled_signatureRequired),
                onBack = returnHome,
                onRetry = returnHome,
                retryLabel = stringRes(R.string.general_back),
            )
        }
        return
    }
    val validationState by vm.validationState.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val failureSheet by vm.failureSheet.collectAsStateWithLifecycle()

    BackHandler { vm.onBack(scanVisit) }

    ScanKeystoneView(
        snackbarHostState = snackbarHostState,
        onBack = { vm.onBack(scanVisit) },
        onScan = { frame -> scanVisit?.let { vm.onScanned(frame, it) } },
        onOpenSettings = {
            runCatching {
                context.startActivity(SettingsUtil.newSettingsIntent(context.packageName))
            }.onFailure {
                scope.launch {
                    snackbarHostState.showSnackbar(message = context.getString(R.string.scan_settings_open_failed))
                }
            }
        },
        onScanStateChange = {},
        validationResult = validationState,
        state = state,
        frameActivation = scanVisit?.foregroundActivation,
    )
    MigrationFailureBottomSheet(failureSheet)
}
