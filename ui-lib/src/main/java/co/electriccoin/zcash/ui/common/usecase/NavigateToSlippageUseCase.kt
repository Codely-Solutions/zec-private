package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import java.math.BigDecimal

class NavigateToSlippageUseCase(
    navigationRouter: NavigationRouter
) {
    internal val requests = PickerRequests<BigDecimal>(navigationRouter)

    suspend operator fun invoke(
        currentSlippage: BigDecimal,
        fiatAmount: BigDecimal?,
        mode: SwapMode
    ): BigDecimal? {
        val args =
            SwapSlippageArgs(
                currentSlippage = currentSlippage.toPlainString(),
                fiatAmount = fiatAmount?.toPlainString(),
                mode = mode
            )
        return requests.open(args.requestId, args)
    }

    fun onSelectionCancelled(args: SwapSlippageArgs) = requests.finish(args.requestId, null)

    fun onSelected(slippage: BigDecimal, args: SwapSlippageArgs) {
        requests.finish(args.requestId, slippage)
    }
}
