package co.electriccoin.zcash.ui.screen.home.backup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.rememberScreenVisit
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import co.electriccoin.zcash.ui.dialogComposable
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.ZodlInfoBottomSheetView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

internal fun NavGraphBuilder.walletBackupInfoDestination(navController: NavController) {
    dialogComposable<SeedBackupInfo> { entry ->
        AndroidWalletBackupInfo(entry) {
            if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AndroidWalletBackupInfo(entry: NavBackStackEntry, dismissLoading: () -> Unit) {
    val viewModel = koinViewModel<WalletBackupInfoViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state == null) {
        ZodlInfoBottomSheetView(
            onBack = dismissLoading,
            primaryButton = ButtonState(text = stringRes(R.string.general_close), onClick = dismissLoading),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        }
    } else {
        val visit = rememberScreenVisit(entry)
        val access by viewModel.backupGrant.collectAsStateWithLifecycle()
        val grant = access
        val displayed = requireNotNull(state)
        val requiresConsent = displayed.checkboxState != null
        WalletBackupInfoView(displayed.copy(secondaryButton = displayed.secondaryButton.copy(onClick = {
            viewModel.postponeBackup(entry.id, visit, grant, requiresConsent, displayed.consentToken)
        })))
    }
}

@Serializable
object SeedBackupInfo
