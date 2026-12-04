package co.electriccoin.zcash.ui.screen.walletbackup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.ZashiSmallTopAppBar
import co.electriccoin.zcash.ui.design.component.ZashiTopAppBarBackNavigation
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun AndroidWalletBackup(args: WalletBackup, sourceEntryId: String) {
    val viewModel = koinViewModel<WalletBackupViewModel> { parametersOf(args, sourceEntryId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = viewModel::onBack)
    val visibleState = state?.takeIf { !it.seed.isRevealed || viewModel.isRevealed }
    if (visibleState == null) {
        WalletBackupLoading(viewModel::onBack)
    } else {
        WalletBackupView(state = visibleState)
    }
}

@Composable
private fun WalletBackupLoading(onBack: () -> Unit) {
    BlankBgScaffold(
        topBar = {
            ZashiSmallTopAppBar(
                title = stringResource(R.string.recoveryPhraseDisplay_screenTitle),
                navigationAction = { ZashiTopAppBarBackNavigation(onBack = onBack) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}

@Serializable
data class WalletBackup(
    val isOpenedFromSeedBackupInfo: Boolean
)
