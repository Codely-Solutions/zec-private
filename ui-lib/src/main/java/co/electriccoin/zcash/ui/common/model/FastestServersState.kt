package co.electriccoin.zcash.ui.common.model

import co.electriccoin.lightwallet.client.model.LightWalletEndpoint

/**
 * @property servers an ascended sorted list of fastest servers, or null if none loaded
 * @property isLoading indicates whether newer data is being loaded
 * @property isAvailable indicates whether the SDK can run a benchmark
 * @property hasCompletedResult distinguishes cached results from interrupted work
 */
data class FastestServersState(
    val servers: List<LightWalletEndpoint>?,
    val isLoading: Boolean,
    val isAvailable: Boolean = true,
    val hasCompletedResult: Boolean = !isLoading && isAvailable,
) {
    val canRefresh get() = isAvailable && !isLoading
}
