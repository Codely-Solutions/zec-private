package co.electriccoin.zcash.ui.screen.home.shieldfunds

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ShieldAmounts
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.reviewAmounts
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.DialogState
import co.electriccoin.zcash.ui.design.component.ZashiScreenDialog
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CompletableDeferred
import org.koin.compose.koinInject

internal class ShieldReview {
    class Request(val amounts: ShieldAmounts, val current: () -> Boolean) {
        val decision = CompletableDeferred<Boolean>()
        fun approve() { decision.complete(current()) }
        fun cancel() { decision.complete(false) }
    }

    private var closed = false

    fun close() {
        closed = true
        pending?.cancel()
    }

    var pending by mutableStateOf<Request?>(null)
        private set

    suspend fun confirm(proposal: ShieldTransactionProposal, current: () -> Boolean): Boolean {
        if (closed || pending != null || !current()) return false
        val request = Request(proposal.reviewAmounts(), current)
        pending = request
        return try {
            request.decision.await() && !closed && current()
        } finally {
            request.cancel()
            pending = null
        }
    }
}

@Composable
internal fun ShieldReviewHost(review: ShieldReview) {
    DisposableEffect(review) { onDispose { review.close() } }
    val request = review.pending ?: return
    val accounts = koinInject<AccountDataSource>().allAccounts.collectAsStateWithLifecycle()
    if (accounts.value == null || !LocalBalancesAvailable.current || !request.current()) {
        LaunchedEffect(request) { request.cancel() }
        return
    }
    ShieldReviewDialog(request.amounts, request::approve, request::cancel)
}

@Composable
internal fun ShieldReviewDialog(amounts: ShieldAmounts, approve: () -> Unit, cancel: () -> Unit) {
    ZashiScreenDialog(
        state = shieldReviewState(amounts, approve, cancel),
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}

internal fun shieldReviewState(amounts: ShieldAmounts, approve: () -> Unit, cancel: () -> Unit): DialogState =
    DialogState(
        title = stringRes(R.string.private_review_shield),
        message = stringRes(
            R.string.private_review_shield_amounts,
            stringRes(amounts.publicInput),
            stringRes(amounts.fee),
            stringRes(amounts.shielded),
        ),
        positive = ButtonState(stringRes(R.string.smartBanner_content_shield_button), onClick = approve),
        negative = ButtonState(stringRes(R.string.general_cancel), onClick = cancel),
        onDismissRequest = cancel,
    )
