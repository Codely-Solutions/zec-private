package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.rememberScreenVisit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun TransactionProgressScreen(args: BoundTransactionProgressArgs, entryId: String) {
    val vm = koinViewModel<TransactionProgressVM> { parametersOf(args) }
    val visit = rememberScreenVisit(LocalLifecycleOwner.current) ?: return
    key(visit) {
        val progress = remember(vm, visit, entryId) { vm.state(visit, entryId) }
        val state by progress.collectAsStateWithLifecycle(initialValue = null)
        BackHandler { state?.onBack?.invoke() }
        state?.let { TransactionProgressView(it) }
    }
}

@Serializable
data object TransactionProgressArgs

@Serializable
data class BoundTransactionProgressArgs(val submissionId: String?)
