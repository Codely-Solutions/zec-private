package co.electriccoin.zcash.ui.screen.error

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.design.util.LocalNavController
import org.koin.compose.koinInject

private class ErrorEntry(val args: ErrorArgs?) : ViewModel()

@Composable
internal fun errorForEntry(entry: NavBackStackEntry, route: Any): ErrorArgs? {
    val errors = koinInject<NavigateToErrorUseCase>()
    val holder = viewModel<ErrorEntry>(viewModelStoreOwner = entry) { ErrorEntry(errors.take(route)) }
    if (holder.args == null) {
        val controller = LocalNavController.current
        LifecycleResumeEffect(entry, lifecycleOwner = entry) {
            if (controller.currentBackStackEntry?.id == entry.id) controller.popBackStack()
            onPauseOrDispose {}
        }
    }
    return holder.args
}

@Composable
internal fun errorStateFor(entry: NavBackStackEntry, args: ErrorArgs): ErrorState {
    val vm = koinViewModel<ErrorVM> { parametersOf(args) }
    val visit = rememberScreenVisit(entry)
    DisposableEffect(vm, visit) {
        onDispose { vm.endVisit() }
    }
    val status by vm.status.collectAsStateWithLifecycle()
    return remember(vm, entry, visit, status) { vm.state(entry.id, visit) }
}

// A paused dismissal may be rejected after the sheet has already slid out of view.
@Composable
internal fun ResumedErrorSheet(entry: NavBackStackEntry, content: @Composable () -> Unit) {
    val visit = rememberScreenVisit(entry) ?: return
    key(visit) { content() }
}
