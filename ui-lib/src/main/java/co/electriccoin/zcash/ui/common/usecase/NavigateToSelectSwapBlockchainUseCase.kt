package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerArgs

class NavigateToSelectSwapBlockchainUseCase(navigationRouter: NavigationRouter) {
    internal val requests = PickerRequests<SwapBlockchain>(navigationRouter)

    suspend operator fun invoke(sourceEntryId: String? = null): SwapBlockchain? {
        val args = SwapBlockchainPickerArgs()
        return requests.open(args.requestId, args, sourceEntryId)
    }

    suspend fun onSelectionCancelled(args: SwapBlockchainPickerArgs) = requests.close(args.requestId)

    suspend fun onSelected(blockchain: SwapBlockchain, args: SwapBlockchainPickerArgs) =
        requests.close(args.requestId, blockchain)
}
