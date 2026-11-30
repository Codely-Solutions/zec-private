package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo

class ShieldFundsFromMessageUseCase(
    private val shieldFunds: ShieldFundsUseCase,
    private val navigationRouter: NavigationRouter,
    private val shieldFundsInfoProvider: ShieldFundsInfoProvider,
    private val walletActionAccess: WalletActionAccess,
) {
    fun action(account: WalletAccount, sourceEntryId: String?): suspend () -> Unit {
        val confirm = shieldFunds.confirm(account, closeCurrentScreen = false, sourceEntryId)
        return shield@{
            val original = sourceEntryId?.let { source ->
                navigationRouter.activeEntry.value?.takeIf { it.id == source && it.hostResumed } ?: return@shield
            }
            val access = walletActionAccess.capture(account) ?: return@shield
            val stillCurrent = {
                access() && (original == null || navigationRouter.activeEntry.value?.let {
                    it.id == original.id && it.routeActivation == original.routeActivation
                } == true)
            }
            if (!stillCurrent()) return@shield
            val showExplainer = shieldFundsInfoProvider.get()
            if (!stillCurrent()) return@shield
            if (showExplainer) {
                navigationRouter.stageResultFrom(sourceEntryId, isStillAllowed = stillCurrent) {
                    NavigationCommand.Forward(listOf(ShieldFundsInfo))
                }
            } else {
                confirm()
            }
        }
    }
}
