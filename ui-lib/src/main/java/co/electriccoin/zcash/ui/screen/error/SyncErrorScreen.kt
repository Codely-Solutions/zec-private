@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.error

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SyncErrorScreen(entry: NavBackStackEntry) {
    val args = errorForEntry(entry, entry.toRoute<SyncErrorArgs>()) as? ErrorArgs.SyncError ?: return
    val vm = koinViewModel<SyncErrorVM> { parametersOf(args, entry.id) }
    LifecycleResumeEffect(vm, lifecycleOwner = entry) {
        vm.beginVisit()
        onPauseOrDispose { vm.endVisit() }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ResumedErrorSheet(entry) { SyncErrorView(state = state) }
}

@Serializable
data class SyncErrorArgs(val token: String = "")
