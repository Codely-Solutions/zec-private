package co.electriccoin.zcash.ui.screen.signkeystonetransaction

import androidx.activity.compose.BackHandler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionView
import co.electriccoin.zcash.ui.screen.reviewtransaction.unavailableReview
import org.koin.core.parameter.parametersOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignKeystoneTransactionScreen(entry: NavBackStackEntry, approvalId: String = "") {
    val vm = koinViewModel<SignKeystoneTransactionVM> { parametersOf(approvalId, entry.id) }
    val visit = rememberScreenVisit(entry)
    SideEffect { vm.onVisit(visit) }
    val state by vm.state.collectAsStateWithLifecycle()
    val bottomSheetState by vm.bottomSheetState.collectAsStateWithLifecycle()
    BackHandler(state != null) { state?.onBack?.invoke() }
    val refusedSigning by vm.refusedSigning.collectAsStateWithLifecycle()
    if (refusedSigning || vm.isUnavailable()) {
        ReviewTransactionView(unavailableReview(vm::closeUnavailable))
    } else {
        state?.let { SignKeystoneTransactionView(it) }
    }
    SignKeystoneTransactionBottomSheet(state = bottomSheetState)
}

@Serializable
object SignKeystoneTransactionArgs

@Serializable
data class BoundKeystoneSignArgs(val approvalId: String)
