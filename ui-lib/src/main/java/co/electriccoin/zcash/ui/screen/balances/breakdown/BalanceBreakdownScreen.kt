package co.electriccoin.zcash.ui.screen.balances.breakdown

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.common.WalletInfoWhileLoading
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BalanceBreakdownScreen(sourceEntryId: String) {
    val vm = koinViewModel<BalanceBreakdownVM> { parametersOf(sourceEntryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    WalletInfoWhileLoading(state, vm::onBack) { BalanceBreakdownView(it) }
}

@Serializable
data object BalanceBreakdownArgs
