package co.electriccoin.zcash.ui.common.usecase

import kotlinx.coroutines.CancellationException
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.ui.common.repository.LedgerProposalRepository
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.screen.connectledger.connect.LedgerConnectArgs

/** Re-pair only the Ledger account that owns the unsigned payment on this sheet. */
class NavigateToLedgerRepairUseCase(
    private val accountDataSource: AccountDataSource,
    private val ledgerRepairTargetRepository: LedgerRepairTargetRepository,
    private val ledger: LedgerProposalRepository,
    private val navigationRouter: NavigationRouter,
) {
    suspend operator fun invoke(entryId: String, expected: HardwarePaymentApproval, current: () -> Boolean) {
        val account = expected.account as? LedgerAccount ?: return
        val confirmed = try {
            accountDataSource.confirmSelection(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The SDK can close during account lookup. Keep the sheet available for retry.
            null
        } ?: return
        navigationRouter.navigateFromVisit(entryId, { current() && confirmed.canOperate() }) {
            if (!ledger.hardwarePayments.cancelLedgerApproval(expected.id, forRepair = true)) {
                return@navigateFromVisit null
            }
            ledger.stopApprovedSigning(expected.id)
            ledgerRepairTargetRepository.set(
                accountUuid = account.sdkAccount.accountUuid,
                zip32AccountIndex = account.zip32AccountIndex,
            )
            NavigationCommand.Replace(listOf(LedgerConnectArgs))
        }
    }
}
