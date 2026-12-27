package co.electriccoin.zcash.ui.screen.addressbook

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanFlow
import co.electriccoin.zcash.ui.screen.send.Send
import co.electriccoin.zcash.ui.screen.send.SendViewModel
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

internal class PickerActions(
    val pick: (String) -> Unit,
    val back: () -> Unit,
    val add: () -> Unit,
    val scan: () -> Unit,
)

@Composable
internal fun SelectABRecipientScreen(controller: NavController, entry: NavBackStackEntry) {
    val visit = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()
    val router = koinInject<NavigationRouter>()
    val owner = remember(entry) { controller.previousBackStackEntry?.takeIf { it.destination.hasRoute<Send>() } }
    val send = owner?.let { koinViewModel<SendViewModel>(viewModelStoreOwner = it) }
    val viewModel = koinViewModel<SelectABRecipientVM>()
    val render by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(visit, owner, send) {
        val current = { visit?.isCurrent() == true && controller.currentBackStackEntry === entry }
        fun navigate(command: NavigationCommand) {
            val grant = access.capture() ?: return
            router.navigateFromVisit(entry.id, { current() && grant() }) { command }
        }
        PickerActions(
            pick = { address ->
                if (send != null && current() && access.capture()?.invoke() == true) {
                    returnRecipient(controller, entry, owner, address, send::editRecipient)
                }
            },
            back = { navigate(NavigationCommand.Back) },
            add = { navigate(NavigationCommand.Forward(listOf(AddZashiABContactArgs(null)))) },
            scan = { navigate(NavigationCommand.Forward(listOf(ScanArgs(ScanFlow.ADDRESS_BOOK)))) }
        )
    }
    BackHandler { actions.back() }
    val grant = access.grant.collectAsStateWithLifecycle().value
    AddressBookView(state = remember(render, actions) { render(actions) }, visit = visit to grant)
}

internal fun returnRecipient(
    controller: NavController,
    entry: NavBackStackEntry,
    owner: NavBackStackEntry?,
    address: String,
    accept: (String) -> Unit,
) {
    if (owner == null || controller.currentBackStackEntry !== entry) return
    if (controller.previousBackStackEntry !== owner) return
    if (controller.popBackStack() && controller.currentBackStackEntry === owner) accept(address)
}

@Serializable
data object SelectABRecipientArgs
