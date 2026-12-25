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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val reportTimeout = 10.seconds

/** Both swap dialogs must stay open on failure and must never dismiss another entry. */
internal class SwapReport(
    private val owner: ViewModel,
    private val access: AppAccessSession,
    private val router: NavigationRouter,
    private val share: suspend (() -> Boolean) -> Boolean,
) {
    enum class Status { READY, PREPARING, FAILED }

    private val progress = MutableStateFlow(Status.READY)
    val status = progress.asStateFlow()

    fun actions(entryId: String, visit: ScreenVisit?, state: Status, label: StringResource): Actions {
        val grant = access.capture()
        val current = { visit?.isCurrent() == true && grant?.invoke() == true }
        val dismiss = { router.navigateFromVisit(entryId, current) { NavigationCommand.Back } }
        val button = ButtonState(
            text = label,
            isEnabled = current() && state != Status.PREPARING,
            isLoading = state == Status.PREPARING,
            onClick = { if (current()) report(current, dismiss) },
        )
        return Actions(button, dismiss)
    }

    data class Actions(val button: ButtonState, val dismiss: () -> Unit)

    @Suppress("TooGenericExceptionCaught")
    private fun report(current: () -> Boolean, dismiss: () -> Unit) {
        if (progress.value == Status.PREPARING) return
        progress.value = Status.PREPARING
        owner.viewModelScope.launch {
            val shared = try {
                withTimeoutOrNull(reportTimeout) { current() && share(current) } == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                progress.value = Status.READY
            }
            if (current()) {
                if (shared) dismiss() else progress.value = Status.FAILED
            }
        }
    }
}
