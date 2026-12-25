package co.electriccoin.zcash.ui.screen.error

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute
import org.koin.core.parameter.parametersOf

@Composable
fun AndroidErrorDialog(entry: NavBackStackEntry) {
    val args = errorForEntry(entry, entry.toRoute<ErrorDialog>()) ?: return
    val vm = koinViewModel<ErrorVM> { parametersOf(args) }
    val state by vm.state.collectAsStateWithLifecycle()
    DialogView(state)
}

@Serializable
data class ErrorDialog(val token: String = "")
