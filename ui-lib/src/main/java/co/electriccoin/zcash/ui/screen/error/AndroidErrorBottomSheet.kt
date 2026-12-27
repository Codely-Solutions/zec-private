package co.electriccoin.zcash.ui.screen.error

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidErrorBottomSheet(entry: NavBackStackEntry) {
    val args = errorForEntry(entry, entry.toRoute<ErrorBottomSheet>()) ?: return
    val state = errorStateFor(entry, args)
    ResumedErrorSheet(entry) { BottomSheetErrorView(state) }
}

@Serializable
data class ErrorBottomSheet(val token: String = "")
