package co.electriccoin.zcash.ui.screen.exchangerate.picker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.common.usecase.scoped
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.util.UUID

@Composable
internal fun CurrencyConversionPickerScreen(
    args: CurrencyConversionPickerArgs,
    controller: NavController,
    entry: NavBackStackEntry,
) {
    val vm = koinViewModel<CurrencyConversionPickerVM> { parametersOf(args) }
    vm.requests.Present(args.requestId, controller, entry) { visit ->
        val raw by vm.state.collectAsStateWithLifecycle()
        val state = remember(raw, visit) { raw.scoped(visit) }
        CurrencyConversionPickerView(state)
    }
}

@Serializable
data class CurrencyConversionPickerArgs(
    val selectedCode: String,
    val requestId: String = UUID.randomUUID().toString()
)
