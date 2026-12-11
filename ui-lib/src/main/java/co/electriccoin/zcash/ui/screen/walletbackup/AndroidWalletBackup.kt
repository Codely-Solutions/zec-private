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
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler { state?.onBack?.invoke() }
    val visit = rememberScreenVisit(entry)
    val access by viewModel.backupGrant.collectAsStateWithLifecycle()
    val grant = access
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
