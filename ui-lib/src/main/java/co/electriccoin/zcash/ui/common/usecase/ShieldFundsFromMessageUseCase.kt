package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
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
        return shield@{
            val original = sourceEntryId?.let { source ->
                navigationRouter.activeEntry.value?.takeIf { it.id == source && it.hostResumed } ?: return@shield
            }
            val access = walletActionAccess.capture(account) ?: return@shield
            val stillOnVisit = {
                original == null || navigationRouter.activeEntry.value?.let {
                    it.id == original.id && it.routeActivation == original.routeActivation
                } == true
            }
            val stillCurrent = { access() && stillOnVisit() }
            if (!stillCurrent()) return@shield
            val showExplainer = shieldFundsInfoProvider.get()
            if (!stillCurrent()) return@shield
            if (showExplainer) {
                navigationRouter.stageResultFrom(sourceEntryId, isStillAllowed = stillCurrent) {
                    NavigationCommand.Forward(listOf(ShieldFundsInfo))
                }
            } else {
                shieldFunds.confirm(
                    account = account,
                    closeCurrentScreen = false,
                    sourceEntryId = sourceEntryId,
                    isStillOrigin = stillOnVisit,
                    canUseOriginalAccess = access,
                    canPresentResult = { original == null || navigationRouter.retainsVisit(original) },
                ).invoke()
            }
        }
    }
}

private fun NavigationRouter.retainsVisit(visit: ActiveNavigationEntry): Boolean =
    (activeEntry.value ?: (this as? NavigationRouterImpl)?.recreatingEntry)?.let {
        it.id == visit.id && it.routeActivation == visit.routeActivation
    } == true
