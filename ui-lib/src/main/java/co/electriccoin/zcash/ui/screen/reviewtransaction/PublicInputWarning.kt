package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationBottomSheet
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One decision per payment attempt. A delayed tap can only answer its original prompt. */
internal class PublicInputWarning {
    private val pending = MutableStateFlow<ZashiConfirmationState?>(null)
    val state = pending.asStateFlow()

    suspend fun confirm(visit: ScreenVisit, total: Zatoshi, valid: Flow<Boolean> = emptyFlow()): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val cancel: () -> Unit = { answer.complete(false) }
        val prompt = ZashiConfirmationState(
            icon = R.drawable.ic_reset_zashi_warning,
            title = stringRes(R.string.private_public_input_title),
            message = stringRes(R.string.private_public_input_total, stringRes(total)),
            primaryAction = ButtonState(
                text = stringRes(R.string.send_orchardWarning_continue),
                style = ButtonStyle.DESTRUCTIVE1,
                onClick = { answer.complete(true) },
            ),
            secondaryAction = ButtonState(text = stringRes(R.string.send_orchardWarning_cancel), onClick = cancel),
            onBack = cancel,
        )
        if (!visit.isCurrent() || !pending.compareAndSet(null, prompt)) return false
        return coroutineScope {
            val watcher = launch { valid.collect { if (!it) answer.complete(false) } }
            try {
                answer.await() && visit.isCurrent()
            } finally {
                watcher.cancel()
                pending.compareAndSet(prompt, null)
            }
        }
    }
}

@Composable
internal fun PublicInputPrompt(warning: PublicInputWarning, visit: ScreenVisit?) {
    val prompt by warning.state.collectAsStateWithLifecycle()
    DisposableEffect(warning, visit) {
        onDispose { warning.state.value?.onBack?.invoke() }
    }
    val current = prompt?.takeIf { visit?.isCurrent() == true } ?: return
    val showAmount = LocalBalancesAvailable.current
    // The standard sheet retains its last content during dismissal. Drop stale amounts immediately.
    key(current, showAmount) {
        val visible = if (showAmount) current else {
            current.copy(message = stringRes(R.string.private_public_input_message))
        }
        ZashiConfirmationBottomSheet(visible)
    }
}
