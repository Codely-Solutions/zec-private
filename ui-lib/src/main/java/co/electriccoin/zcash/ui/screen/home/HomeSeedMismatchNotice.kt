package co.electriccoin.zcash.ui.screen.home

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
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationUIState
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationViewModel
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import co.electriccoin.zcash.ui.screen.deletewallet.ResetFromWalletRecovery
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.deletewallet.awaitWalletRecoveryHost
import org.koin.compose.koinInject
import co.electriccoin.zcash.ui.design.R as DesignR

@Composable
internal fun HomeSeedMismatchNotice(
    mismatch: Boolean,
    isStillMismatched: () -> Boolean,
    canDismiss: Boolean,
    content: @Composable () -> Unit,
) {
    val auth = koinActivityViewModel<AuthenticationViewModel>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val support = koinInject<SendEmailUseCase>()
    val appState = koinInject<ApplicationStateProvider>()
    val reset = koinInject<ResetProgressStore>()
    val walletWriteAccess = koinInject<WalletWriteAccess>()
    val authentication by auth.appAccessAuthenticationResultState.collectAsStateWithLifecycle()
    val welcome by auth.showWelcomeAnimation.collectAsStateWithLifecycle()
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val grant by auth.appAccessSession.grant.collectAsStateWithLifecycle()
    val originalGrant = grant
    var resetWalletVersion by remember(mismatch, originalGrant) { mutableStateOf<Long?>(null) }
    val ownsMismatch = {
        auth.appAccessSession.permits(originalGrant) && isStillMismatched() && !reset.isPending.value &&
            allowMismatchAccess(auth.appAccessAuthenticationResultState.value, auth.showWelcomeAnimation.value)
    }
    val canAct = { ownsMismatch() && lifecycle.currentState == Lifecycle.State.RESUMED }

    val reviewedWallet = resetWalletVersion
    if (reviewedWallet != null) {
        val ownsReview = {
            resetWalletVersion == reviewedWallet && walletWriteAccess.token() == reviewedWallet && ownsMismatch()
        }
        ResetFromWalletRecovery(
            canReview = { ownsReview() && lifecycle.currentState == Lifecycle.State.RESUMED },
            awaitHost = { awaitWalletRecoveryHost(lifecycle, appState, ownsReview) },
            onBack = { resetWalletVersion = null },
        )
    } else {
        content()
        SeedMismatchNotice(
            mismatch = mismatch,
            authorized = originalGrant != null && allowMismatchNotice(authentication, welcome, lifecycleState),
            canDismiss = canDismiss,
            onSupport = { support.sendBlankSupport(canAct) },
            onReset = { if (canAct()) resetWalletVersion = walletWriteAccess.token() },
        )
    }
}

internal fun allowMismatchNotice(
    authentication: AuthenticationUIState,
    welcome: Boolean,
    lifecycle: Lifecycle.State,
): Boolean =
    lifecycle == Lifecycle.State.RESUMED && allowMismatchAccess(authentication, welcome)

private fun allowMismatchAccess(authentication: AuthenticationUIState, welcome: Boolean): Boolean =
    !welcome && (
        authentication == AuthenticationUIState.Successful || authentication == AuthenticationUIState.NotRequired
        )

@Composable
internal fun SeedMismatchNotice(
    mismatch: Boolean,
    authorized: Boolean,
    canDismiss: Boolean,
    onSupport: () -> Unit,
    onReset: (() -> Unit)? = null,
) {
    var dismissed by remember(mismatch) { mutableStateOf(false) }
    if (mismatch && authorized && !dismissed) {
        val dismiss = if (canDismiss) ({ dismissed = true }) else null
        AppAlertDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.private_wallet_local_data_unavailable),
            text = {
                Column {
                    Text(stringResource(R.string.private_wallet_reopen_for_data))
                    if (onReset != null) {
                        TextButton(onClick = onReset) { Text(stringResource(R.string.deleteWallet_title)) }
                    }
                }
            },
            confirmButtonText = stringResource(R.string.private_wallet_contact_support),
            onConfirmButtonClick = onSupport,
            dismissButtonText = if (canDismiss) stringResource(DesignR.string.general_close) else null,
            onDismissButtonClick = dismiss,
        )
    }
}
