package co.electriccoin.zcash.ui.screen.walletbackup

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun AndroidWalletBackup(args: WalletBackup, entry: NavBackStackEntry) {
    val viewModel = koinViewModel<WalletBackupViewModel> { parametersOf(args) }
    val snapshot by viewModel.state.collectAsStateWithLifecycle()
    val visit = rememberScreenVisit(entry)
    val access by viewModel.backupGrant.collectAsStateWithLifecycle()
    val grant = access
    val state =
        snapshot?.takeIf { grant != null && it.first === grant && viewModel.backupGrant.value === grant }?.second
    BackHandler(enabled = state != null) { state?.onBack?.invoke() }
    state?.let { displayed ->
        WalletBackupView(displayed.copy(secondaryButton = displayed.secondaryButton?.copy(onClick = {
            viewModel.postponeBackup(entry.id, visit, grant)
        })))
    }
}

@Serializable
data class WalletBackup(
    val isOpenedFromSeedBackupInfo: Boolean
)
