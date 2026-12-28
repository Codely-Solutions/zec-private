package co.electriccoin.zcash.ui.screen.swap.mismatch

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ReportStatus
import co.electriccoin.zcash.ui.screen.swap.SwapReport

class SwapQuoteMismatchVM(
    args: SwapQuoteMismatchArgs,
    navigationRouter: NavigationRouter,
    sendEmailUseCase: SendEmailUseCase,
    access: AppAccessSession,
    selection: SelectedAccountUUIDProvider,
    wallet: WalletWriteAccess,
) : ViewModel() {
    private val revision = selection.revision
    private val generation = wallet.token()
    private val report = SwapReport(this, access, navigationRouter) { current ->
        val allowed = { current() && selection.revision == revision && wallet.permits(generation) }
        allowed() && sendEmailUseCase.shareMismatch(args, allowed)
    }
    internal val status = report.status

    internal fun state(entryId: String, visit: ScreenVisit?, status: ReportStatus): SwapQuoteMismatchState {
        val actions = report.actions(entryId, visit, status, stringRes(R.string.send_report))
        return SwapQuoteMismatchState(
            title = stringRes(R.string.swap_mismatch_title),
            paragraphs = buildList {
                if (status == ReportStatus.FAILED) add(stringRes(R.string.private_swap_report_failed))
                add(stringRes(R.string.swap_mismatch_msg_1))
                add(stringRes(R.string.swap_mismatch_msg_2))
                add(stringRes(R.string.swap_mismatch_msg_3))
            },
            goBackButton = ButtonState(text = stringRes(R.string.swap_mismatch_goBack), onClick = actions.dismiss),
            reportButton = actions.button,
            onBack = actions.dismiss,
        )
    }
}
