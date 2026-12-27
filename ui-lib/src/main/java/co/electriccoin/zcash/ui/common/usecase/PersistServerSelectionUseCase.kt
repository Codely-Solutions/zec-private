package co.electriccoin.zcash.ui.common.usecase

import android.app.Application
import cash.z.ecc.android.sdk.type.ServerValidation
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

class PersistServerSelectionUseCase(
    private val application: Application,
    private val walletRepository: WalletRepository,
    private val synchronizerProvider: SynchronizerProvider,
    private val getAutomaticEndpoint: GetAutomaticEndpointUseCase,
) {
    suspend fun persistAutomatic() = save(automatic = true) { getAutomaticEndpoint() }

    suspend fun persistManual(endpoint: LightWalletEndpoint) = save(automatic = false) {
        if (!WalletRelay.canValidate(endpoint)) return@save null
        val engine = synchronizerProvider.getSynchronizer()
        endpoint.takeIf { engine.validateServerEndpoint(application, it) == ServerValidation.Valid }
    }

    private suspend fun save(automatic: Boolean, resolve: suspend () -> LightWalletEndpoint?) {
        val version = walletRepository.endpointVersion
        // Bound discovery and validation only. Never time out a preference write that might commit.
        val stored = runCatchingRecoverable {
            val endpoint = withTimeoutOrNull(SELECTION_TIMEOUT) { resolve() } ?: return@runCatchingRecoverable false
            walletRepository.updateWalletEndpoint(endpoint, automatic, version)
        }.getOrDefault(false)
        if (!stored) throw PersistEndpointException()
    }
}

private val SELECTION_TIMEOUT = 30.seconds
