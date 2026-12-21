package co.electriccoin.zcash.ui.common.usecase

import kotlinx.coroutines.CancellationException
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.screen.connectledger.connect.LedgerConnectArgs

/**
 * Ends the signing session the way Cancel does, then opens the Ledger connect flow to pair the
 * selected account again, with that account as the flow's target: a Ledger that exports another
 * viewing key is then reported as the wrong Ledger rather than added. The account's ZIP 32 index
 * goes with it when its binding still holds one, so the scan screen can offer it.
 *
 * The account is read before the session ends, so nothing suspends between leaving the sign sheet
 * and opening the flow.
 */
class NavigateToLedgerRepairUseCase(
    private val accountDataSource: AccountDataSource,
    private val ledgerRepairTargetRepository: LedgerRepairTargetRepository,
    private val cancelLedgerSigning: CancelLedgerSigningUseCase,
    private val navigationRouter: NavigationRouter,
) {
    suspend operator fun invoke(entryId: String, expected: WalletAccount?, current: () -> Boolean) {
        val account: WalletAccount
        val confirmed = try {
            account = expected ?: accountDataSource.getSelectedAccount()
            accountDataSource.confirmSelection(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The SDK can close during account lookup. Keep the sheet available for retry.
            return
        } ?: return
        navigationRouter.navigateFromVisit(entryId, { current() && confirmed.canOperate() }) {
            cancelLedgerSigning.endSession()
            ledgerRepairTargetRepository.set(
                accountUuid = account.sdkAccount.accountUuid,
                zip32AccountIndex = (account as? LedgerAccount)?.zip32AccountIndex,
            )
            NavigationCommand.Replace(listOf(LedgerConnectArgs))
        }
    }
}
