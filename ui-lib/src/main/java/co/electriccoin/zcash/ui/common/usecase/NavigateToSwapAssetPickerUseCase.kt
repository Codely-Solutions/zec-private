package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs

class NavigateToSwapAssetPickerUseCase(
    navigationRouter: NavigationRouter
) {
    internal val requests = PickerRequests<SwapAsset>(navigationRouter)

    suspend operator fun invoke(onlyChainTicker: String? = null, sourceEntryId: String? = null): SwapAsset? {
        val args = SwapAssetPickerArgs(onlyChainTicker = onlyChainTicker)
        return requests.open(args.requestId, args, sourceEntryId)
    }

    suspend fun onSelectionCancelled(args: SwapAssetPickerArgs) = requests.close(args.requestId)

    suspend fun onSelected(asset: SwapAsset, args: SwapAssetPickerArgs) = requests.close(args.requestId, asset)
}
