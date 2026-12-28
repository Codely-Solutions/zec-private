package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ReportStatus
import co.electriccoin.zcash.ui.screen.swap.SwapReport

class SwapSupportVM(
    private val args: SwapSupportArgs,
    private val metadata: MetadataRepository,
    private val accounts: AccountDataSource,
    access: AppAccessSession,
    private val wallet: WalletWriteAccess,
    navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
) : ViewModel() {
    private val revision = accounts.selectionRevision
    private val generation = wallet.token()
    private val report = SwapReport(this, access, navigationRouter, ::share)
    internal val status = report.status

    internal fun state(entryId: String, visit: ScreenVisit?, status: ReportStatus): SwapSupportState {
        val actions = report.actions(entryId, visit, status, stringRes(R.string.reportSwap_report))
        val failed = status == ReportStatus.FAILED
        return SwapSupportState(
            title = stringRes(R.string.reportSwap_title),
            message = stringRes(if (failed) R.string.private_swap_report_failed else R.string.reportSwap_msg),
            reportIssueButton = actions.button,
            onBack = actions.dismiss,
        )
    }

    private suspend fun share(current: () -> Boolean): Boolean {
        val allowed = { current() && accounts.selectionRevision == revision && wallet.permits(generation) }
        val tracked = metadata.trackedSwap(args.depositAddress)?.takeIf {
            allowed() && it.current() && it.saved.depositAddress == args.depositAddress
        }
        val confirmed = tracked?.let { accounts.confirmSelection(it.account) }
        return tracked != null && confirmed != null && sendEmailUseCase.shareSwap(tracked.saved) {
            allowed() && tracked.current() && confirmed.canOperate()
        }
    }
}
