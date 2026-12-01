package co.electriccoin.zcash.ui.screen.exportvk

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.component.ZashiSmallTopAppBar
import co.electriccoin.zcash.ui.design.component.ZashiTopAppBarBackNavigation
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun ExportVKScreen(sourceEntryId: String) {
    val vm = koinViewModel<ExportVKVM> { parametersOf(sourceEntryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = vm::onBack)
    state?.let { ExportVKView(state = it) } ?: ExportVKLoading(onBack = vm::onBack)
}

@Composable
internal fun ExportVKLoading(onBack: () -> Unit) {
    BlankBgScaffold(topBar = {
        ZashiSmallTopAppBar(navigationAction = { ZashiTopAppBarBackNavigation(onBack = onBack) })
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            CircularScreenProgressIndicator()
        }
    }
}

@Serializable
data object ExportVKArgs
