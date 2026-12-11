package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.error.DialogView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun ORSwapConfirmationScreen(entry: NavBackStackEntry) {
    val vm = koinViewModel<ORSwapConfirmationVM>()
    val state by vm.state.collectAsStateWithLifecycle()
    val access = koinInject<AppAccessSession>()
    val displayedGrant by access.grant.collectAsStateWithLifecycle()
    val grant = displayedGrant
    val visit = rememberScreenVisit(entry)
    val dialogState by vm.dialogState.collectAsStateWithLifecycle()
    BackHandler { state?.onBack?.invoke() }
    state?.let { rendered ->
        ORSwapConfirmationView(
            rendered.withFundingPermission(entry.id) { visit?.isCurrent() == true && access.permits(grant) }
        )
    }
    dialogState?.let { DialogView(state = it) }
}

@Serializable
data object ORSwapConfirmationArgs
