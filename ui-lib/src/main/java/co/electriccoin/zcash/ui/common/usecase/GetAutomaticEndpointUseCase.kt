package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.repository.WalletRepository

class GetAutomaticEndpointUseCase(
    private val walletRepository: WalletRepository,
    private val lightWalletEndpointProvider: LightWalletEndpointProvider,
    private val getSelectedEndpoint: GetSelectedEndpointUseCase,
) {
    suspend operator fun invoke(): LightWalletEndpoint =
        this(
            fastest =
                walletRepository.fastestEndpoints.value.servers
                    ?.firstOrNull(),
            persisted = getSelectedEndpoint()
        )

    // A custom server or relay has no current benchmark. Ignore cached results from a previous route.
    operator fun invoke(fastest: LightWalletEndpoint?, persisted: LightWalletEndpoint?): LightWalletEndpoint {
        val bundled = lightWalletEndpointProvider.getEndpoints()
        if (persisted == null || persisted !in bundled || WalletRelay.isRelay(persisted)) {
            return lightWalletEndpointProvider.getDefaultEndpoint()
        }
        return fastest?.takeIf { it in bundled } ?: persisted
    }
}
