package co.electriccoin.zcash.ui.screen.deletewallet

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import org.koin.compose.koinInject

@Composable
internal fun UnavailableWalletRecovery(
    walletViewModel: WalletViewModel,
    reset: ResetProgressStore,
    hasAppAccess: () -> Boolean,
) {
    val appState = koinInject<ApplicationStateProvider>()
    val support = koinInject<SendEmailUseCase>()
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val foreground by appState.isInForeground.collectAsStateWithLifecycle(initialValue = false)
    val retryPending by walletViewModel.isWalletReadPending.collectAsStateWithLifecycle()
    var reviewingReset by remember { mutableStateOf(false) }
    val ownsRecovery = {
        hasAppAccess() && !reset.isPending.value && walletViewModel.secretState.value == SecretState.UNAVAILABLE
    }
    val canAct = { ownsRecovery() && foreground && lifecycle.currentState == Lifecycle.State.RESUMED }
    val canReset = { !retryPending && canAct() && walletViewModel.canResetUnavailableWallet() }
    if (reviewingReset) {
        ResetFromWalletRecovery(
            canReview = { reviewingReset && canReset() },
            awaitHost = {
                awaitWalletRecoveryHost(lifecycle, appState) {
                    reviewingReset && ownsRecovery() && walletViewModel.canResetUnavailableWallet()
                }
            },
            onBack = { reviewingReset = false },
        )
    } else {
        AppAlertDialog(
            onDismissRequest = activity::finish,
            title = stringResource(R.string.wallet_store_unavailable_title),
            text = {
                Column {
                    Text(stringResource(R.string.wallet_store_unavailable_message))
                    TextButton(onClick = { if (canReset()) reviewingReset = true }, enabled = !retryPending) {
                        Text(stringResource(R.string.deleteWallet_title))
                    }
                }
            },
            confirmButtonText = stringResource(R.string.wallet_initialization_retry),
            onConfirmButtonClick = { walletViewModel.retryWalletRead(canAct) },
            dismissButtonText = stringResource(R.string.support_header),
            onDismissButtonClick = { support.sendBlankSupport(canAct) },
        )
    }
}
