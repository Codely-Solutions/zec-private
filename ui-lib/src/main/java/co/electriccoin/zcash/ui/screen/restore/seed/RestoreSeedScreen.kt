package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.compose.ObserveFieldPaste
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable

@Composable
fun RestoreSeedScreen(vm: RestoreSeedVM) {
    val state by vm.state.collectAsStateWithLifecycle()
    val suggestionsState = vm.suggestionsState.collectAsStateWithLifecycle().value
    SecureScreen()
    val visit = rememberScreenVisit(LocalLifecycleOwner.current)
    LifecycleResumeEffect(vm) {
        onPauseOrDispose { vm.coverDraft() }
    }
    BackHandler(state != null) { state?.onBack?.invoke() }
    val current = state ?: return
    if (visit?.isCurrent() != true) return
    if (vm.covered.value) {
        CoveredRecoveryWords(current) {
            if (visit.isCurrent()) vm.covered.value = false
        }
    } else if (suggestionsState != null) {
        ObserveFieldPaste(vm.fieldPaste) { RestoreSeedView(current, suggestionsState) }
    }
}

@Serializable
data object RestoreSeedArgs
