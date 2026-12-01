package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.WalletServerSelectionProvider
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class GetSelectedEndpointUseCase(
    private val walletServerSelectionProvider: WalletServerSelectionProvider
) {
    fun observe() =
        walletServerSelectionProvider.serverSelection
            .map { it?.endpoint }
            .distinctUntilChanged()

    suspend operator fun invoke() = walletServerSelectionProvider.getServerSelection()?.endpoint
}
