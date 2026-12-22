package co.electriccoin.zcash.ui.screen.editaccount

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.compose.koinInject
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun EditAccountScreen(args: EditAccountArgs, entry: NavBackStackEntry) {
    val vm = koinViewModel<EditAccountVM> { parametersOf(args) }
    val wallet = koinInject<WalletWriteAccess>()
    val access = koinInject<AppAccessSession>()
    val grant by access.grant.collectAsStateWithLifecycle()
    val visit = rememberScreenVisit(entry)
    LaunchedEffect(vm, visit, grant) {
        val version = wallet.token()
        val shown = grant
        if (visit != null && shown != null) {
            vm.display(EditVisit(entry.id, version) {
                visit.isCurrent() && wallet.permits(version) && access.permits(shown)
            })
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(state != null) { state?.onBack?.invoke() }
    state?.let { EditAccountView(it) }
}
