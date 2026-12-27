package co.electriccoin.zcash.ui.screen.connectledger.handshake

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import co.electriccoin.zcash.ui.rememberWalletActionOrigin
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPermissionGate
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun LedgerHandshakeScreen(entry: NavBackStackEntry) {
    val vm = koinViewModel<LedgerHandshakeVM>()
    val owner = rememberWalletActionOrigin(entry)
    LaunchedEffect(owner) { vm.display(owner) }
    val state by vm.state.collectAsStateWithLifecycle()

    LedgerBluetoothPermissionGate(
        permissionRequestNonce = state.permissionRequestNonce,
        enableBluetoothRequestNonce = state.enableBluetoothRequestNonce,
        onPermissionsGranted = vm::onPermissionsGranted,
        onPermissionsDenied = vm::onPermissionsDenied,
        onBluetoothEnabled = vm::onBluetoothEnabled,
        onBluetoothEnableDeclined = vm::onBluetoothEnableDeclined,
    )

    BackHandler { state.onBack() }

    LedgerHandshakeView(state)
    state.selectionError?.let { AppAlertDialog(it) }
}

@Serializable
data object LedgerHandshakeArgs
