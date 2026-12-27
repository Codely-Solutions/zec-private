package co.electriccoin.zcash.ui.screen.error

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute

@Composable
fun AndroidErrorDialog(entry: NavBackStackEntry) {
    val args = errorForEntry(entry, entry.toRoute<ErrorDialog>()) ?: return
    val state = errorStateFor(entry, args)
    DialogView(state)
}

@Serializable
data class ErrorDialog(val token: String = "")
