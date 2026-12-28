package co.electriccoin.zcash.ui.screen.error

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

internal enum class ReportStatus {
    READY,
    PREPARING,
    FAILED;

    fun button(click: () -> Unit) = ButtonState(
        text = stringRes(if (this == FAILED) R.string.error_retry_share else R.string.error_share_diagnostics),
        isEnabled = this != PREPARING,
        isLoading = this == PREPARING,
        onClick = click,
    )
}

/** Opening the share sheet hands off the report. Only the user can choose a recipient. */
internal class DiagnosticReport(private val owner: ViewModel) {
    private var job: Job? = null
    private val progress = MutableStateFlow(ReportStatus.READY)
    val status = progress.asStateFlow()

    fun cancel() {
        job?.cancel()
        job = null
        progress.value = ReportStatus.READY
    }

    fun open(current: () -> Boolean, prepare: suspend () -> Boolean, close: () -> Unit) {
        if (!current() || job?.isActive == true) return
        progress.value = ReportStatus.PREPARING
        val task = owner.viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val opened = runCatchingRecoverable {
                    withTimeoutOrNull(10.seconds) { current() && prepare() } == true
                }.getOrDefault(false)
                ensureActive()
                if (current()) {
                    if (opened) close() else progress.value = ReportStatus.FAILED
                }
            } finally {
                if (job === coroutineContext[Job] && progress.value == ReportStatus.PREPARING) {
                    progress.value = ReportStatus.READY
                }
            }
        }
        job = task
        task.start()
    }
}
