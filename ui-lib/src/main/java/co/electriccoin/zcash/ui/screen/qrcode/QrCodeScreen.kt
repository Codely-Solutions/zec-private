package co.electriccoin.zcash.ui.screen.qrcode

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun QrCodeScreen(addressType: Int, entry: NavBackStackEntry) {
    val vm = koinViewModel<QrCodeVM> { parametersOf(addressType) }
    val qrCodeState by vm.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val visit = rememberScreenVisit(entry)
    DisposableEffect(vm, visit) {
        vm.visit.value = visit
        onDispose { vm.visit.compareAndSet(visit, null) }
    }
    val onBack = { vm.onBack(entry.id, visit) }
    BackHandler(enabled = visit?.isCurrent() == true, onBack = onBack)
    QrCodeView(
        state = qrCodeState,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
    )
}
