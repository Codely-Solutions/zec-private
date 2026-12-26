package co.electriccoin.zcash.ui.screen.resync.height

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import co.electriccoin.zcash.ui.screen.common.BlockHeightView
import co.electriccoin.zcash.ui.screen.common.LceRenderer
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun ResyncHeightScreen() {
    val viewModel = koinViewModel<ResyncHeightVM>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    SecureScreen()
    LceRenderer(state) {
        BackHandler { it.onBack() }
        BlockHeightView(it)
    }
}

@Serializable
data object ResyncHeightArgs
