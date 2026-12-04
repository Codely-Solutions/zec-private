package co.electriccoin.zcash.ui.screen.restore.info

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidSeedInfo(sourceEntryId: String) {
    val navigationRouter = koinInject<NavigationRouter>()
    val scope = rememberCoroutineScope()
    SeedInfoView(
        state = SeedInfoState(onBack = onBack@{
            val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return@onBack
            scope.launch { navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back } }
        }),
    )
}

@Serializable
object SeedInfo
