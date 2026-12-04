package co.electriccoin.zcash.ui.screen.home.backup

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.common.WalletInfoWhileLoading
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidWalletBackupInfo(sourceEntryId: String) {
    val viewModel = koinViewModel<WalletBackupInfoViewModel> { parametersOf(sourceEntryId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    WalletInfoWhileLoading(state, viewModel::onBack) { WalletBackupInfoView(it) }
}

@Serializable
object SeedBackupInfo
