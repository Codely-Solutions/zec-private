package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val reportTimeout = 10.seconds

class SwapSupportVM(
    private val args: SwapSupportArgs,
    private val metadata: MetadataRepository,
    private val accounts: AccountDataSource,
    private val access: AppAccessSession,
    private val wallet: WalletWriteAccess,
    private val navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
) : ViewModel() {
    internal enum class Status { READY, PREPARING, FAILED }

    private val revision = accounts.selectionRevision
    private val generation = wallet.token()
    private val progress = MutableStateFlow(Status.READY)
    internal val status = progress.asStateFlow()

    internal fun state(entryId: String, visit: ScreenVisit?, status: Status): SwapSupportState {
        val grant = access.capture()
        val current = { visit?.isCurrent() == true && grant?.invoke() == true }
        val dismiss = {
            navigationRouter.navigateFromVisit(entryId, current) { NavigationCommand.Back }
        }
        return SwapSupportState(
            title = stringRes(R.string.reportSwap_title),
            message = stringRes(
                if (status == Status.FAILED) R.string.private_swap_report_failed else R.string.reportSwap_msg,
            ),
            reportIssueButton = ButtonState(
                text = stringRes(R.string.reportSwap_report),
                isEnabled = current() && status != Status.PREPARING,
                isLoading = status == Status.PREPARING,
                onClick = { if (current()) report(current, dismiss) },
            ),
            onBack = dismiss,
        )
    }

    private fun report(current: () -> Boolean, dismiss: () -> Unit) {
        if (progress.value == Status.PREPARING) return
        progress.value = Status.PREPARING
        viewModelScope.launch {
            val shared = try {
                withTimeoutOrNull(reportTimeout) { share(current) } == true
            } finally {
                progress.value = Status.READY
            }
            if (current()) {
                if (shared) dismiss() else progress.value = Status.FAILED
            }
        }
    }

    // Metadata and Android chooser failures leave the dialog available without logging the report.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun share(current: () -> Boolean): Boolean = try {
        val allowed = { current() && accounts.selectionRevision == revision && wallet.permits(generation) }
        val tracked = metadata.trackedSwap(args.depositAddress)?.takeIf {
            allowed() && it.current() && it.saved.depositAddress == args.depositAddress
        }
        val confirmed = tracked?.let { accounts.confirmSelection(it.account) }
        tracked != null && confirmed != null && sendEmailUseCase.shareSwap(tracked.saved) {
            allowed() && tracked.current() && confirmed.canOperate()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
