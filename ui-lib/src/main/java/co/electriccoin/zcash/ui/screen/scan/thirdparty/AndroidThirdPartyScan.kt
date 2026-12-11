package co.electriccoin.zcash.ui.screen.scan.thirdparty

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun AndroidThirdPartyScan(entry: NavBackStackEntry, walletRoutesAllowed: Boolean) {
    val vm = koinViewModel<ThirdPartyScanViewModel>()
    val visit = rememberScreenVisit(entry)
    val grant by vm.grant.collectAsStateWithLifecycle()
    val state = remember(vm, entry.id, walletRoutesAllowed, visit, grant) {
        vm.stateForVisit(entry.id, walletRoutesAllowed, visit, grant)
    }
    BackHandler(enabled = state.actionsEnabled, onBack = state.onBack)
    ThirdPartyScanView(state)
}

@Serializable
object ThirdPartyScan
