package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.compose.ObserveFieldPaste
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import kotlinx.serialization.Serializable

@Composable
fun RestoreSeedScreen(vm: RestoreSeedVM) {
    val state by vm.state.collectAsStateWithLifecycle()
    val suggestionsState = vm.suggestionsState.collectAsStateWithLifecycle().value
    SecureScreen()
    BackHandler(state != null) { state?.onBack?.invoke() }
    if (state != null && suggestionsState != null) {
        state?.let { ObserveFieldPaste(vm.fieldPaste) { RestoreSeedView(it, suggestionsState) } }
    }
}

@Serializable
data object RestoreSeedArgs
