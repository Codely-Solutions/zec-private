package co.electriccoin.zcash.ui.screen.taxexport

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import org.koin.compose.koinInject
import org.koin.androidx.compose.koinViewModel

@Composable
fun AndroidTaxExport(entry: NavBackStackEntry) {
    val visit = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()
    val viewModel = koinViewModel<TaxExportViewModel>()
    val account by viewModel.accounts.collectAsStateWithLifecycle(null)
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val state = viewModel.createState(account, progress, entry.id) {
        val grant = access.capture()
        val current = { visit?.isCurrent() == true && grant?.invoke() == true }
        current
    }
    LaunchedEffect(progress, visit) {
        if (progress == TaxExportViewModel.Progress.SHARED && visit != null) state.onBack()
    }
    BackHandler { state.onBack() }
    TaxExportView(
        state = state,
    )
}
