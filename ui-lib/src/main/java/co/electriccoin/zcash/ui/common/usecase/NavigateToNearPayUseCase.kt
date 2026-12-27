package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.screen.pay.PayArgs

class NavigateToNearPayUseCase(
    private val swapRepository: SwapRepository,
    private val navigationRouter: NavigationRouter,
    private val rejectIfSelectedAccountCannotSpend: RejectIfSelectedAccountCannotSpendUseCase,
) {
    /**
     * A selected account that cannot spend gets the unsupported-operation error instead of the
     * flow, whose only outcome is spending from it.
     */
    suspend operator fun invoke() {
        if (rejectIfSelectedAccountCannotSpend()) return
        swapRepository.requestRefreshAssets()
        navigationRouter.forward(PayArgs)
    }
}
