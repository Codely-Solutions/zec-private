package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
    val current by vm.publication.collectAsState()
    if (!vm.owns(current)) {
        LaunchedEffect(visit) { vm.leaveStale(entry.id) { visit?.isCurrent() == true } }
        return
    }
    val allowed = { visit?.isCurrent() == true && access.permits(grant) && vm.owns(current) }
    val rendered = state?.takeIf { allowed() && vm.canDisplay(it) }?.withFundingPermission(entry.id, allowed)
    BackHandler(enabled = rendered != null) { rendered?.onBack?.invoke() }
    rendered?.let { ORSwapConfirmationView(it) }
    dialogState?.let { dialog ->
        DialogView(
            state = dialog.copy(
                positive = dialog.positive.copy(onClick = { if (allowed()) dialog.positive.onClick() }),
                negative = dialog.negative.copy(onClick = { if (allowed()) dialog.negative.onClick() }),
                onBack = { if (allowed()) dialog.onBack() },
            )
        )
    }
}

// Keep the shipping destination ID for saved stacks. Without an ID the screen can only go back.
@Serializable
data object ORSwapConfirmationArgs

@Serializable
data class BoundDepositArgs(val publicationId: String)
