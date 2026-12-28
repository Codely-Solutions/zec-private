package co.electriccoin.zcash.ui.screen.hotfix.enhancement

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.usecase.FixEnhancementUseCase
import co.electriccoin.zcash.ui.common.usecase.validTransactionId
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class EnhancementHotfixVM(
    private val entryId: String,
    private val navigationRouter: NavigationRouter,
    private val fixEnhancement: FixEnhancementUseCase,
) : ViewModel() {
    private var text = ""
    private var request: Job? = null
    private var exit: Job? = null
    private var revision = 0L
    private val content: MutableStateFlow<EphemeralHotfixState> = MutableStateFlow(render())
    val state = content.asStateFlow()

    private fun render(loading: Boolean = false, notice: Int? = null): EphemeralHotfixState {
        val version = ++revision
        return transactionRefreshState(
            text, loading, notice,
            onEdit = {
                if (request?.isActive != true) {
                    text = it
                    content.value = render()
                }
            },
            onRefresh = { if (version == revision && notice != R.string.private_tx_requested) refresh(text) },
            onBack = ::onBack,
        )
    }

    private fun onBack() {
        val visit = navigationRouter.origins?.captureVisit(entryId) ?: return
        if (exit?.isActive == true) return
        request?.cancel()
        exit = navigationRouter.queueFromVisit(viewModelScope, entryId, visit.isCurrent) { NavigationCommand.Back }
    }

    private fun refresh(id: String) {
        val visit = navigationRouter.origins?.captureVisit(entryId) ?: return
        if (exit?.isActive == true || request?.isActive == true || !validTransactionId(id.trim())) return
        request = viewModelScope.launch {
            content.value = render(loading = true)
            try {
                val result = runCatchingRecoverable { fixEnhancement(id.trim(), visit.isCurrent) }
                if (visit.isCurrent()) {
                    content.value = render(
                        notice = if (result.isSuccess) R.string.private_tx_requested else R.string.private_tx_failed
                    )
                }
            } finally {
                if (content.value.button.isLoading) content.value = render()
            }
        }
    }
}

internal fun transactionRefreshState(
    text: String,
    loading: Boolean,
    notice: Int?,
    onEdit: (String) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
): EphemeralHotfixState {
    val valid = validTransactionId(text.trim())
    return EphemeralHotfixState(
        address = TextFieldState(value = stringRes(text), isEnabled = !loading, onValueChange = onEdit),
        button = ButtonState(
            text = stringRes(R.string.private_tx_request),
            isEnabled = valid && !loading && notice != R.string.private_tx_requested,
            isLoading = loading,
            onClick = onRefresh,
        ),
        info = when {
            text.isNotBlank() && !valid -> stringRes(R.string.private_tx_invalid)
            notice != null -> stringRes(notice)
            else -> null
        },
        onBack = onBack,
        title = stringRes(R.string.private_tx_title),
        message = stringRes(R.string.private_tx_description),
        subtitle = stringRes(R.string.transactionList_transactionId),
    )
}
