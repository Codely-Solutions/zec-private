package co.electriccoin.zcash.ui.screen.connectledger.handshake

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPermissionGate
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun LedgerHandshakeScreen(sourceEntryId: String) {
    val vm = koinViewModel<LedgerHandshakeVM> { parametersOf(sourceEntryId) }
    val state by vm.state.collectAsStateWithLifecycle()

    LedgerBluetoothPermissionGate(
        sourceEntryId = sourceEntryId,
        prompts = vm.bluetoothPromptState,
        canUsePrompt = vm::acceptsDeviceCallback,
        permissionRequest = state.permissionRequest,
        enableBluetoothRequest = state.enableBluetoothRequest,
        onPermissionsGranted = vm::onPermissionsGranted,
        onPermissionsDenied = vm::onPermissionsDenied,
        onBluetoothEnabled = vm::onBluetoothEnabled,
        onBluetoothEnableDeclined = vm::onBluetoothEnableDeclined,
    )

    BackHandler { state.onBack() }

    LedgerHandshakeView(state)
}

@Serializable
data object LedgerHandshakeArgs
