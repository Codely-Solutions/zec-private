package co.electriccoin.zcash.ui.screen.swap.picker

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.usecase.FilterSwapBlockchainsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.component.listitem.ListItemState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SwapBlockchainPickerVM(
    private val args: SwapBlockchainPickerArgs,
    private val navigateToSelectSwapBlockchain: NavigateToSelectSwapBlockchainUseCase,
    private val filterSwapBlockchains: FilterSwapBlockchainsUseCase,
) : ViewModel() {
    internal val requests get() = navigateToSelectSwapBlockchain.requests

    private val selection = MutableStateFlow(createState(""))
    val state = selection.asStateFlow()

    private fun createState(text: String): SwapAssetPickerState =
        SwapAssetPickerState(
            data = SwapAssetPickerDataState.Success(
                filterSwapBlockchains(text).map { chain ->
                    ListItemState(
                        bigIcon = chain.chainIcon,
                        smallIcon = null,
                        title = chain.chainName,
                        subtitle = null,
                        onClick = { onBlockchainClick(chain) },
                        contentType = "blockchain",
                        key = chain.chainTicker
                    )
                }
            ),
            onBack = ::onBack,
            search = TextFieldState(value = stringRes(text), onValueChange = ::onSearchTextChange),
            title = stringRes(R.string.swapAndPay_addressBookSelectChain)
        )

    private fun onSearchTextChange(text: String) {
        selection.value = createState(text)
    }

    private fun onBlockchainClick(asset: SwapBlockchain) =
        navigateToSelectSwapBlockchain.onSelected(asset, args)

    private fun onBack() = navigateToSelectSwapBlockchain.onSelectionCancelled(args)
}
