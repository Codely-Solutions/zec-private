package co.electriccoin.zcash.ui.screen.addressbook

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun SelectABRecipientScreen(args: SelectABRecipientArgs, entryId: String) {
    val viewModel = koinViewModel<SelectABRecipientVM> { parametersOf(args, entryId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler { state.onBack() }
    AddressBookView(state = state, showRecipientEntryWhileLoading = true)
}

@Serializable
data class SelectABRecipientArgs(val sendEntryId: String)
