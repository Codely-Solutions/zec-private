package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import java.math.BigDecimal

class NavigateToSlippageUseCase(navigationRouter: NavigationRouter) {
    internal val requests = PickerRequests<BigDecimal>(navigationRouter)

    suspend operator fun invoke(
        currentSlippage: BigDecimal,
        fiatAmount: BigDecimal?,
        mode: SwapMode,
        sourceEntryId: String? = null,
    ): BigDecimal? {
        val args = SwapSlippageArgs(
            currentSlippage = currentSlippage.toPlainString(),
            fiatAmount = fiatAmount?.toPlainString(),
            mode = mode,
        )
        return requests.open(args.requestId, args, sourceEntryId)
    }

    suspend fun onSelectionCancelled(args: SwapSlippageArgs) = requests.close(args.requestId)

    suspend fun onSelected(slippage: BigDecimal, args: SwapSlippageArgs) = requests.close(args.requestId, slippage)
}
