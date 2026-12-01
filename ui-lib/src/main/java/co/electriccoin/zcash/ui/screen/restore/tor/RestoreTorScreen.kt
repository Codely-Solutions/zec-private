package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.common.LceRenderer
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestoreTorScreen(args: RestoreTorArgs, seedEntry: RestoreSeedVM, sourceEntryId: String, canStart: () -> Boolean) {
    val vm = koinViewModel<RestoreTorVM> { parametersOf(args, seedEntry, sourceEntryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val reopenRequest by vm.reopenRequests.collectAsStateWithLifecycle()
    LceRenderer(vm.bindSetupOwner(state, canStart)) {
        RestoreTorView(it, canDismiss = vm::canDismiss, reopenRequest = reopenRequest)
    }
}

@Serializable
data class RestoreTorArgs(
    val sessionId: String,
    val blockHeight: Long
)
