package co.electriccoin.zcash.ui.common.usecase

import android.app.Application
import cash.z.ecc.android.sdk.type.ServerValidation
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import java.io.IOException

class PersistServerSelectionUseCase(
    private val application: Application,
    private val walletRepository: WalletRepository,
    private val synchronizerProvider: SynchronizerProvider,
    private val getAutomaticEndpoint: GetAutomaticEndpointUseCase,
) {
    suspend fun persistAutomatic() {
        val version = walletRepository.endpointVersion
        val endpoint = getAutomaticEndpoint()
        persistFlagAndEndpoint(true, endpoint, version)
    }

    @Throws(PersistEndpointException::class)
    suspend fun persistManual(endpoint: LightWalletEndpoint) {
        val version = walletRepository.endpointVersion
        requireAvailableRoute(endpoint)
        when (val result = validateServerEndpoint(endpoint)) {
            ServerValidation.Valid -> persistFlagAndEndpoint(false, endpoint, version)
            is ServerValidation.InValid -> throw PersistEndpointException(result.reason.message)
            ServerValidation.Running -> throw PersistEndpointException(null)
        }
    }

    private suspend fun requireAvailableRoute(endpoint: LightWalletEndpoint) {
        if (!WalletRelay.canValidate(endpoint)) throw PersistEndpointException(null)
    }

    private suspend fun persistFlagAndEndpoint(isAutomatic: Boolean, endpoint: LightWalletEndpoint, version: Long) {
        val stored = try {
            walletRepository.updateWalletEndpoint(endpoint, isAutomatic, version)
        } catch (_: IOException) {
            false
        }
        if (!stored) throw PersistEndpointException(null)
    }

    private suspend fun validateServerEndpoint(endpoint: LightWalletEndpoint) =
        synchronizerProvider
            .getSynchronizer()
            .validateServerEndpoint(application, endpoint)
}
