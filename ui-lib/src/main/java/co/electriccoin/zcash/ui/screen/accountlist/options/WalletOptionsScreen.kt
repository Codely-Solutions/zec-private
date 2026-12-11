package co.electriccoin.zcash.ui.screen.accountlist.options

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun WalletOptionsScreen(args: WalletOptionsArgs, entry: NavBackStackEntry) {
    val vm = koinViewModel<WalletOptionsVM> { parametersOf(args) }
    val visit = rememberScreenVisit(entry)
    SideEffect { vm.onVisit(entry.id, visit) }
    val state by vm.state.collectAsStateWithLifecycle()
    WalletOptionsView(state)
}

/**
 * @param accountKeyId The hardware wallet account's `AccountUuid.toStorageKeyId()`.
 */
@Serializable
internal data class WalletOptionsArgs(
    val accountKeyId: String
)
