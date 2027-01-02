package co.electriccoin.zcash.ui.screen.swap

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.error.DiagnosticReport
import co.electriccoin.zcash.ui.screen.error.ReportStatus

/** Both swap dialogs must stay open on failure and must never dismiss another entry. */
internal class SwapReport(
    owner: ViewModel,
    private val access: AppAccessSession,
    private val router: NavigationRouter,
    private val share: suspend (() -> Boolean) -> Boolean,
) {
    private val handoff = DiagnosticReport(owner)
    val status = handoff.status

    fun actions(entryId: String, visit: ScreenVisit?, state: ReportStatus, label: StringResource): Actions {
        val grant = access.capture()
        val current = { visit?.isCurrent() == true && grant?.invoke() == true }
        val dismiss = { router.navigateFromVisit(entryId, current) { NavigationCommand.Back } }
        val button = ButtonState(
            text = label,
            isEnabled = current() && state != ReportStatus.PREPARING,
            isLoading = state == ReportStatus.PREPARING,
            onClick = { handoff.open(current, { share(current) }, dismiss) },
        )
        return Actions(button, dismiss) { action ->
            handoff.open(current, { action(current) }, {})
        }
    }

    data class Actions(
        val button: ButtonState,
        val dismiss: () -> Unit,
        val runOnVisit: (suspend (() -> Boolean) -> Boolean) -> Unit,
    )
}
