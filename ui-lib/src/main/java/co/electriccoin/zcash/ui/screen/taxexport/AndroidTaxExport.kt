package co.electriccoin.zcash.ui.screen.taxexport

import androidx.activity.compose.BackHandler
import co.electriccoin.zcash.ui.NavigationRouter
import org.koin.compose.koinInject
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.exportdata.ExportGate
import co.electriccoin.zcash.ui.screen.exportdata.ExportKind
import org.koin.androidx.compose.koinViewModel

@Composable
fun AndroidTaxExport(entry: NavBackStackEntry) {
    val viewModel = koinViewModel<TaxExportViewModel>()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    if (progress == TaxExportViewModel.Progress.SHARED) {
        val visit = rememberScreenVisit(entry)
        val router = koinInject<NavigationRouter>()
        LaunchedEffect(visit) {
            if (visit != null) router.navigateFromVisit(entry.id, visit::isCurrent) { NavigationCommand.Back }
        }
        return
    }
    ExportGate(entry, ExportKind.HISTORY) { valid ->
        HistoryForm(entry, viewModel, progress, valid)
    }
}

@Composable
private fun HistoryForm(
    entry: NavBackStackEntry,
    viewModel: TaxExportViewModel,
    progress: TaxExportViewModel.Progress,
    valid: () -> Boolean,
) {
    val visit = rememberScreenVisit(entry)
    val account by viewModel.accounts.collectAsStateWithLifecycle(null)
    val year by viewModel.selectedYear.collectAsStateWithLifecycle()
    val state = viewModel.createState(account, progress, entry.id, year) {
        val current = { visit?.isCurrent() == true && valid() }
        current
    }
    BackHandler { state.onBack() }
    TaxExportView(
        state = state,
    )
}
