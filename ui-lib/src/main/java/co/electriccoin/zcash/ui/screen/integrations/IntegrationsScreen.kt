package co.electriccoin.zcash.ui.screen.integrations

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.currentBackStackEntryAsState
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import kotlinx.serialization.Serializable

// Android may restore the former two-item sheet from an earlier installation.
@Composable
internal fun IntegrationsScreen(entry: NavBackStackEntry) {
    val nav = LocalNavController.current
    val current = nav.currentBackStackEntryAsState().value
    LaunchedEffect(entry, current) {
        if (nav.currentBackStackEntry === entry) {
            nav.navigate(MoreArgs) { popUpTo(entry.destination.id) { inclusive = true } }
        }
    }
}

@Serializable
data object IntegrationsArgs
