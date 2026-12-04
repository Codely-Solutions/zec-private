package co.electriccoin.zcash.ui.screen.restore.info

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidSeedInfo(sourceEntryId: String) = SeedInfoRoute(sourceEntryId, koinInject())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeedInfoRoute(
    sourceEntryId: String,
    navigationRouter: NavigationRouter,
    sheetState: SheetState = rememberScreenModalBottomSheetState(),
) {
    val scope = rememberCoroutineScope()
    var dismissing by remember(sourceEntryId) { mutableStateOf(false) }
    var reopenRequest by remember(sourceEntryId) { mutableStateOf(0L) }
    SeedInfoView(
        state = SeedInfoState(onBack = onBack@{
            if (dismissing) return@onBack
            val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId)
            if (ownsVisit == null) {
                reopenRequest++
                return@onBack
            }
            dismissing = true
            scope.launch {
                val left = navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back }
                if (!left) reopenRequest++
                dismissing = false
            }
        }),
        sheetState = sheetState,
        reopenRequest = reopenRequest,
    )
}

@Serializable
object SeedInfo
