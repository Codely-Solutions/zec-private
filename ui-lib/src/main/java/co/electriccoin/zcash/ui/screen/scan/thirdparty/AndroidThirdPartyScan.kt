package co.electriccoin.zcash.ui.screen.scan.thirdparty

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun AndroidThirdPartyScan(sourceEntryId: String, walletRoutesAllowed: Boolean) {
    val vm = koinViewModel<ThirdPartyScanViewModel> { parametersOf(sourceEntryId, walletRoutesAllowed) }
    val state = vm.state.collectAsStateWithLifecycle().value
    BackHandler(onBack = state.onBack)
    ThirdPartyScanView(state)
}

@Serializable
object ThirdPartyScan
