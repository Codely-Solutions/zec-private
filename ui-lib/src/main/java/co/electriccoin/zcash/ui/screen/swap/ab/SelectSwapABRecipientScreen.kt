package co.electriccoin.zcash.ui.screen.swap.ab

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.util.UUID

@Composable
internal fun SelectSwapABRecipientScreen(
    args: SelectABSwapRecipientArgs,
    controller: NavController,
    entry: NavBackStackEntry,
) {
    val viewModel = koinViewModel<SelectSwapABRecipientVM> { parametersOf(args) }
    viewModel.requests.Present(args.requestId, controller, entry) { visit ->
        val contacts by viewModel.contacts.collectAsStateWithLifecycle()
        val state = remember(contacts, visit) { viewModel.render(contacts, visit) }
        BackHandler { state.onBack() }
        AddressBookView(state = state, visit = visit)
    }
}

@Serializable
data class SelectABSwapRecipientArgs(
    val requestId: String = UUID.randomUUID().toString(),
    val network: String? = null
)
