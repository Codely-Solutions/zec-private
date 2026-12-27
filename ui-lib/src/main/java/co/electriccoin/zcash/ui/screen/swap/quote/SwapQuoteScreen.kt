package co.electriccoin.zcash.ui.screen.swap.quote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.compose.runtime.SideEffect
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.reviewtransaction.PublicInputPrompt
import org.koin.core.parameter.parametersOf
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun SwapQuoteScreen(entry: NavBackStackEntry) {
    val vm = koinViewModel<SwapQuoteVM> { parametersOf(entry.id) }
    val visit = rememberScreenVisit(entry)
    SideEffect { vm.onVisit(visit) }
    val state by vm.state.collectAsStateWithLifecycle()
    val displayed = state
    SwapQuoteView(
        if (displayed is SwapQuoteState.Success) {
            val button = displayed.primaryButton
            displayed.copy(primaryButton = button.copy(onClick = { if (visit?.isCurrent() == true) button.onClick() }))
        } else {
            displayed
        }
    )
    PublicInputPrompt(vm.publicInputs, visit)
}

@Serializable
data object SwapQuoteArgs
