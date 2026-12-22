package co.electriccoin.zcash.ui.screen.swap.slippage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.common.usecase.scoped
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.model.SwapMode
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.util.UUID

@Composable
internal fun SwapSlippageScreen(
    args: SwapSlippageArgs,
    controller: NavController,
    entry: NavBackStackEntry,
) {
    val vm = koinViewModel<SwapSlippageVM> { parametersOf(args) }
    vm.requests.Present(args.requestId, controller, entry) { visit ->
        val raw by vm.state.collectAsStateWithLifecycle()
        val state = remember(raw, visit) { raw.scoped(visit) }
        SwapSlippageView(state)
    }
}

@Serializable
data class SwapSlippageArgs(
    val currentSlippage: String,
    val fiatAmount: String?,
    val mode: SwapMode,
    val requestId: String = UUID.randomUUID().toString()
)
