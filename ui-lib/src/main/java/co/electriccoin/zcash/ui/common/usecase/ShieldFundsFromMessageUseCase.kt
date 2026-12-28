package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldVisit
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo

class ShieldFundsFromMessageUseCase(
    private val shieldFunds: ShieldFundsUseCase,
    private val navigationRouter: NavigationRouter,
    private val shieldFundsInfoProvider: ShieldFundsInfoProvider,
) {
    internal suspend operator fun invoke(message: HomeMessageData.ShieldFunds, visit: ShieldVisit) {
        if (!visit.permits()) return
        val showInfo = shieldFundsInfoProvider.get()
        if (!visit.permits()) return
        if (showInfo) {
            navigationRouter.forward(ShieldFundsInfo)
        } else {
            shieldFunds(visit.review::confirm, closeCurrentScreen = false) {
                visit.matches(it, message.owner, message.zatoshi)
            }
        }
    }
}
