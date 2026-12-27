@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.addressbook

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.compose.koinInject
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun AddressBookScreen(controller: NavController, entry: NavBackStackEntry) {
    val viewModel = koinViewModel<AddressBookVM>()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val resumed = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()
    val grant = access.grant.collectAsStateWithLifecycle().value
    val state = remember(contacts, resumed, grant) {
        viewModel.render(contacts, PickerVisit(entry.id) {
            resumed?.isCurrent() == true && access.permits(grant) && controller.currentBackStackEntry === entry
        })
    }
    BackHandler { state.onBack() }
    AddressBookView(state = state, visit = resumed to grant)
}

@Serializable
data object AddressBookArgs
