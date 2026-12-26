package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.core.parameter.parametersOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.androidx.compose.koinViewModel

@Composable
fun AndroidReviewTransaction(args: ReviewTransactionArgs, entry: NavBackStackEntry) {
    val vm = koinViewModel<ReviewTransactionVM> { parametersOf(args, entry.id) }
    val visit = rememberScreenVisit(entry)
    SideEffect { vm.onVisit(visit) }
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state != null) { state?.onBack?.invoke() }
    state?.let { ReviewTransactionView(it) }
    PublicInputPrompt(vm.publicInputs, visit)
}
