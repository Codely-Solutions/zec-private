package co.electriccoin.zcash.ui.screen.signledgertransaction

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPermissionGate
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun LedgerSignScreen(entryId: String, approvalId: String = "") {
    val vm = koinViewModel<LedgerSignVM> { parametersOf(approvalId, entryId) }
    LifecycleResumeEffect(vm) {
        val end = vm.beginVisit()
        onPauseOrDispose { end() }
    }
    val state by vm.state.collectAsStateWithLifecycle()

    if (vm.canRequestBluetooth()) {
        LedgerBluetoothPermissionGate(
            permissionRequestNonce = state?.permissionRequestNonce ?: 0,
            enableBluetoothRequestNonce = state?.enableBluetoothRequestNonce ?: 0,
            onPermissionsGranted = vm::onPermissionsGranted,
            onPermissionsDenied = vm::onPermissionsDenied,
            onBluetoothEnabled = vm::onBluetoothEnabled,
            onBluetoothEnableDeclined = vm::onBluetoothEnableDeclined,
        )
    }

    LedgerSignSheet(state)
}

@Serializable
data object LedgerSignArgs

@Serializable
data class BoundLedgerSignArgs(val approvalId: String)
