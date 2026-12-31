package co.electriccoin.zcash.ui.screen.taxexport

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.exportdata.ExitExport
import co.electriccoin.zcash.ui.screen.exportdata.ExportGate
import co.electriccoin.zcash.ui.screen.exportdata.ExportKind
import org.koin.androidx.compose.koinViewModel

@Composable
fun AndroidTaxExport(entry: NavBackStackEntry) {
    val viewModel = koinViewModel<TaxExportViewModel>()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    if (progress == TaxExportViewModel.Progress.SHARED) {
        ExitExport(entry)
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
