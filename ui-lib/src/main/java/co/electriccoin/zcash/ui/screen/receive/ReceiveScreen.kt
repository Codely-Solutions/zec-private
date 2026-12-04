@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.receive

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun ReceiveScreen(entryId: String) {
    val receiveVM = koinViewModel<ReceiveVM> { parametersOf(entryId) }
    val state by receiveVM.state.collectAsStateWithLifecycle()
    val topAppBarViewModel = koinActivityViewModel<ZashiTopAppBarVM>()
    val appBarState by topAppBarViewModel.state.collectAsStateWithLifecycle()

    BackHandler {
        state.onBack()
    }

    ReceiveView(
        state = state,
        appBarState = appBarState,
    )
}

@Serializable
data object ReceiveArgs
