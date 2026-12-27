package co.electriccoin.zcash.ui.screen.walletbackup

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.usecase.WalletBackupDecisionUseCase.Decision
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun AndroidWalletBackup(args: WalletBackup, entry: NavBackStackEntry) {
    val viewModel = koinViewModel<WalletBackupViewModel> { parametersOf(args) }
    androidx.lifecycle.compose.LifecycleResumeEffect(entry, lifecycleOwner = entry) {
        onPauseOrDispose { viewModel.pause() }
    }
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose { viewModel.dismiss() }
    }
    val snapshot by viewModel.state.collectAsStateWithLifecycle()
    val visit = rememberScreenVisit(entry)
    val access by viewModel.backupGrant.collectAsStateWithLifecycle()
    val grant = access
    val confirmed by viewModel.confirmed.collectAsStateWithLifecycle()
    if (confirmed != false) {
        androidx.compose.runtime.LaunchedEffect(confirmed, visit, grant) {
            if (confirmed == true) viewModel.closeConfirmed(entry.id, visit, grant)
        }
        return
    }
    val shown = snapshot?.takeIf {
        grant != null && it.grant === grant && viewModel.backupGrant.value === grant
    }
    BackHandler(enabled = shown != null) { shown?.content?.onBack?.invoke() }
    if (shown != null) {
        val state = shown.content
        if (state.seed.isRevealed && (visit?.isCurrent() != true || !viewModel.visible(shown))) return
        val later = state.secondaryButton
        val displayed = if (later == null) state else state.copy(
            primaryButton = state.primaryButton.copy(onClick = {
                viewModel.decide(entry.id, visit, shown, Decision.CONFIRM)
            }),
            secondaryButton = later.copy(onClick = {
                viewModel.decide(entry.id, visit, shown, Decision.POSTPONE)
            }),
        )
        WalletBackupView(displayed)
    }
}

@Serializable
data class WalletBackup(
    val isOpenedFromSeedBackupInfo: Boolean
)
