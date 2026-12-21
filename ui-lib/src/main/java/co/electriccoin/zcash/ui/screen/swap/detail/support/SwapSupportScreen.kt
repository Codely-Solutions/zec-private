package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun SwapSupportScreen(args: SwapSupportArgs, entry: NavBackStackEntry) {
    val vm = koinViewModel<SwapSupportVM> { parametersOf(args) }
    val visit = rememberScreenVisit(entry)
    val status by vm.status.collectAsStateWithLifecycle()
    SwapSupportView(vm.state(entry.id, visit, status))
}

@Serializable
data class SwapSupportArgs(
    val depositAddress: String
)
