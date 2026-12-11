@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.receive

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable

@Composable
internal fun ReceiveScreen(entry: NavBackStackEntry) {
    val receiveVM = koinActivityViewModel<ReceiveVM>()
    val visit = rememberScreenVisit(entry)
    val states = remember(receiveVM, entry.id, visit) { receiveVM.states(entry.id, visit) }
    val state by states.collectAsStateWithLifecycle(receiveVM.loading(entry.id, visit))
    val topAppBarViewModel = koinActivityViewModel<ZashiTopAppBarVM>()
    val appBarState by topAppBarViewModel.state.collectAsStateWithLifecycle()

    BackHandler(enabled = visit?.isCurrent() == true) {
        receiveVM.onBack(entry.id, visit)
    }

    ReceiveView(
        state = state,
        appBarState = appBarState,
    )
}

@Serializable
data object ReceiveArgs
