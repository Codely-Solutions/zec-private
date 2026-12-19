package co.electriccoin.zcash.ui.screen.balances.spendable

import co.electriccoin.zcash.ui.screen.home.shieldfunds.BindShieldVisit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpendableBalanceScreen() {
    val vm = koinViewModel<SpendableBalanceVM>()
    BindShieldVisit(vm.shieldVisit)
    val state by vm.state.collectAsStateWithLifecycle()
    SpendableBalanceView(state)
}

@Serializable
data object SpendableBalanceArgs
