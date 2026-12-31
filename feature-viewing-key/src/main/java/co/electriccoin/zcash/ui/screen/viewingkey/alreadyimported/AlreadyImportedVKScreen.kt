package co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun AlreadyImportedVKScreen(selectionFailed: Boolean = false) {
    val vm = koinViewModel<AlreadyImportedVKVM>()
    val state by vm.state.collectAsStateWithLifecycle()
    AlreadyImportedVKView(if (selectionFailed) vm.selectionFailed else state)
}

/** The sheet shown when the key belongs to an account the wallet already holds. */
@Serializable
internal data object AlreadyImportedVKArgs

@Serializable
internal data object SelectionFailedVKArgs
