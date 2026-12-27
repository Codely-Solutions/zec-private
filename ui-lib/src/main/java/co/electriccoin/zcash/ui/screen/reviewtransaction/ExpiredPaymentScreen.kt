package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.rememberScreenVisit

/** Restored legacy routes have no approval. Never attach them to a newer proposal. */
@Composable
internal fun ExpiredPaymentScreen(entry: NavBackStackEntry, router: NavigationRouter) {
    val visit = rememberScreenVisit(entry)
    val state = unavailableReview {
        if (visit != null) router.navigateFromVisit(entry.id, visit::isCurrent) { NavigationCommand.Back }
    }
    BackHandler(onBack = state.onBack)
    ReviewTransactionView(state)
}
