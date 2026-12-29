package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun TransactionDetailScreen(transactionDetailArgs: TransactionDetailArgs, entry: NavBackStackEntry) {
    val vm: TransactionDetailVM = koinViewModel { parametersOf(transactionDetailArgs) }
    val visit = BindHistoryVisit(vm, entry) { vm.captureDetailVisit = it }
    val mainTopAppBarVM = koinActivityViewModel<ZashiTopAppBarVM>()
    val mainAppBarState by mainTopAppBarVM.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val owner = state.unreadMemoOwner
    LaunchedEffect(visit, owner) {
        if (owner != null) vm.markDisplayedMemo(owner)
    }
    BackHandler { state.onBack() }
    TransactionDetailView(state = state, mainAppBarState = mainAppBarState)
}

@Serializable
data class TransactionDetailArgs(
    val transactionId: String
)

internal typealias HistoryVisit = () -> Pair<String, () -> Boolean>

@Composable
internal fun BindHistoryVisit(owner: Any, entry: NavBackStackEntry, bind: (HistoryVisit?) -> Unit): HistoryVisit {
    val visit = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()
    val wallet = koinInject<WalletWriteAccess>()
    val grant by access.grant.collectAsStateWithLifecycle()
    val active: HistoryVisit = remember(owner, visit, entry, grant) {
        val authorized = grant
        val token = wallet.token()
        val current = { visit?.isCurrent() == true && access.permits(authorized) && wallet.permits(token) }
        return@remember { entry.id to current }
    }
    DisposableEffect(active) {
        bind(active)
        onDispose { bind(null) }
    }
    return active
}
