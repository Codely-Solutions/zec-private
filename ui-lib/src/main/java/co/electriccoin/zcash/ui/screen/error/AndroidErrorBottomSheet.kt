package co.electriccoin.zcash.ui.screen.error

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidErrorBottomSheet(entry: NavBackStackEntry) {
    val args = errorForEntry(entry, entry.toRoute<ErrorBottomSheet>()) ?: return
    val vm = koinViewModel<ErrorVM> { parametersOf(args) }
    val state by vm.state.collectAsStateWithLifecycle()
    BottomSheetErrorView(state)
}

@Serializable
data class ErrorBottomSheet(val token: String = "")
