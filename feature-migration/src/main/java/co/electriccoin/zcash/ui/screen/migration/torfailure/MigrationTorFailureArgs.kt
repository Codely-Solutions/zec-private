package co.electriccoin.zcash.ui.screen.migration.torfailure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

// Restored legacy dialogs close without changing the wallet's Tor setting.
@Serializable
data object MigrationTorFailureArgs

@Composable
fun MigrationTorFailureScreen(sourceEntryId: String) {
    val router = koinInject<NavigationRouter>()
    LaunchedEffect(sourceEntryId) {
        router.custom { entry -> NavigationCommand.Back.takeIf { entry?.id == sourceEntryId } }
    }
}
