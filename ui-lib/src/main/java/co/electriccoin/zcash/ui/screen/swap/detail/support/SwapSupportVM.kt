package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.datasource.NEAR_SWAP_PROVIDER
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.ExternalUrl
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
    private val navigationRouter: NavigationRouter,
    private val copy: CopyToClipboardUseCase,
    private val sendEmailUseCase: SendEmailUseCase,
) : ViewModel() {
    private val revision = accounts.selectionRevision
    private val generation = wallet.token()
    private val report = SwapReport(this, access, navigationRouter, ::share)
    internal val status = report.status

    internal fun state(entryId: String, visit: ScreenVisit?, status: ReportStatus): SwapSupportState {
        val actions = report.actions(entryId, visit, status, stringRes(R.string.reportSwap_report))
        return SwapSupportState(
            title = stringRes(R.string.reportSwap_title),
            message = stringRes(R.string.reportSwap_msg),
            failed = status == ReportStatus.FAILED,
            copyAddress = { actions.runOnVisit { current -> withSaved(current, ::copyAddress) } },
            openSupport = {
                actions.runOnVisit { current ->
                    withSaved(current) { swap, allowed -> openForm(swap, entryId, allowed) }
                }
            },
            reportIssueButton = actions.button,
            onBack = actions.dismiss,
        )
    }

    private fun copyAddress(swap: TransactionSwapMetadata, allowed: () -> Boolean): Boolean {
        val address = swap.depositAddress
        if (address.isBlank() || !allowed()) return false
        copy(address)
        return true
    }

    private fun openForm(swap: TransactionSwapMetadata, entryId: String, allowed: () -> Boolean): Boolean {
        if (swap.provider != NEAR_SWAP_PROVIDER || !allowed()) return false
        navigationRouter.navigateFromVisit(entryId, allowed) {
            NavigationCommand.Forward(listOf(ExternalUrl("https://near.com/support")))
        }
        return true
    }

    private suspend fun share(current: () -> Boolean): Boolean =
        withSaved(current) { swap, allowed -> sendEmailUseCase.shareSwap(swap, allowed) }

    private suspend fun withSaved(
        current: () -> Boolean,
        act: suspend (TransactionSwapMetadata, () -> Boolean) -> Boolean,
    ): Boolean {
        val allowed = { current() && accounts.selectionRevision == revision && wallet.permits(generation) }
        val tracked = metadata.trackedSwap(args.depositAddress)?.takeIf {
            allowed() && it.current() && it.saved.depositAddress == args.depositAddress
        }
        val confirmed = tracked?.let { accounts.confirmSelection(it.account) }
        return tracked != null && confirmed != null && act(tracked.saved) {
            allowed() && tracked.current() && confirmed.canOperate()
        }
    }
}
