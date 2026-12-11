package co.electriccoin.zcash.ui.screen.accountlist

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun AccountListScreen(entry: NavBackStackEntry) {
    val viewModel = koinViewModel<AccountListVM>()
    val visit = rememberScreenVisit(entry)
    SideEffect { viewModel.onVisit(entry.id, visit) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selectionError by viewModel.selectionError.collectAsStateWithLifecycle()
    BackHandler { state.onBack() }
    AccountListView(state)
    selectionError?.let { AppAlertDialog(it) }
}

@Serializable
object AccountListArgs
