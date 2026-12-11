package co.electriccoin.zcash.ui.screen.transactionnote

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.design.util.tryRequestFocus
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.transactionnote.view.TransactionNoteView
import co.electriccoin.zcash.ui.screen.transactionnote.viewmodel.TransactionNoteViewModel
import co.electriccoin.zcash.ui.screen.transactionnote.viewmodel.TransactionNoteVisit
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidTransactionNote(transactionNote: TransactionNote, entry: NavBackStackEntry, navController: NavController) {
    val viewModel = koinViewModel<TransactionNoteViewModel> { parametersOf(transactionNote) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val resumed = rememberScreenVisit(entry)
    val appAccess = koinInject<AppAccessSession>()
    val grant by appAccess.grant.collectAsStateWithLifecycle()
    val noteVisit = remember(resumed, grant, entry, navController) {
        val displayedGrant = grant
        val isCurrent = {
            resumed?.isCurrent() == true && appAccess.permits(displayedGrant) &&
                navController.currentBackStackEntry?.id == entry.id
        }
        TransactionNoteVisit(isCurrent) { isCurrent() && navController.popBackStack() }
    }
    DisposableEffect(viewModel, noteVisit) {
        viewModel.showVisit(noteVisit)
        onDispose { viewModel.hideVisit(noteVisit) }
    }
    var hasBeenAutofocused by rememberSaveable { mutableStateOf(false) }
    TransactionNoteView(
        state = state,
        onSheetOpen = { focusRequester ->
            if (!hasBeenAutofocused) {
                hasBeenAutofocused = focusRequester.tryRequestFocus() ?: true
            }
        }
    )
}
