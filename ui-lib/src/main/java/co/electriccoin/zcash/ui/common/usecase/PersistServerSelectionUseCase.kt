package co.electriccoin.zcash.ui.common.usecase

import android.app.Application
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.ServerValidation
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletServerSelection
import co.electriccoin.zcash.ui.common.provider.WalletServerSelectionProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.effectiveEndpoint
import co.electriccoin.zcash.ui.common.provider.replacementForRetiredEndpoint
import co.electriccoin.zcash.ui.design.R as DesignR
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.IOException

class PersistServerSelectionUseCase(
    private val application: Application,
    private val walletServerSelectionProvider: WalletServerSelectionProvider,
    private val synchronizerProvider: SynchronizerProvider,
    private val getAutomaticEndpoint: GetAutomaticEndpointUseCase,
    private val walletTransport: WalletTransportAccess,
    private val lightWalletEndpointProvider: LightWalletEndpointProvider,
) {
    suspend fun persistAutomatic(isStillAllowed: () -> Boolean = { true }): Boolean {
        val version = walletServerSelectionProvider.writeVersion
        val endpoint = getAutomaticEndpoint()
        val effective = lightWalletEndpointProvider.effectiveEndpoint(endpoint)
        return persistSelection(WalletServerSelection(effective, isAutomatic = true), version, isStillAllowed)
    }

    @Throws(PersistEndpointException::class)
    suspend fun persistManual(endpoint: LightWalletEndpoint, isStillAllowed: () -> Boolean = { true }): Boolean {
        val version = walletServerSelectionProvider.writeVersion
        val result = validateServerEndpoint(endpoint, isStillAllowed)
        if (!isStillAllowed() || result == null) return false
        return when (result) {
            ServerValidation.Valid ->
                persistSelection(WalletServerSelection(endpoint, isAutomatic = false), version, isStillAllowed)
            is ServerValidation.InValid -> throw PersistEndpointException(result.reason.message)
            ServerValidation.Running -> throw PersistEndpointException(null)
        }
    }

    private suspend fun persistSelection(
        selection: WalletServerSelection,
        version: Long,
        isStillAllowed: () -> Boolean,
    ): Boolean {
        val caller = currentCoroutineContext()
        val permitsWrite = { caller.isActive && isStillAllowed() }
        if (!permitsWrite()) return false
        val saved = walletTransport.ifIdleSwitch {
            if (!permitsWrite()) return@ifIdleSwitch false
            val previous = walletServerSelectionProvider.getServerSelection() ?: return@ifIdleSwitch false
            val currentEndpoint = lightWalletEndpointProvider.effectiveEndpoint(previous.endpoint)
            val changingEndpoint = currentEndpoint != selection.endpoint
            if (changingEndpoint &&
                walletTransport.awaitingEndpointReplacement(synchronizerProvider.coordinatorEngine)
            ) {
                return@ifIdleSwitch null
            }
            var replaced: Synchronizer? = null
            var awaitingReplacement = false
            val canCommit = {
                val allowed = permitsWrite()
                if (allowed && changingEndpoint) {
                    replaced = synchronizerProvider.coordinatorEngine
                    awaitingReplacement = walletTransport.awaitingEndpointReplacement(replaced)
                }
                allowed && !awaitingReplacement
            }
            currentCoroutineContext().ensureActive()
            val committed = walletServerSelectionProvider.storeServerSelection(
                selection, version, isStillAllowed = canCommit,
            ) {
                if (replaced != null) walletTransport.retire(replaced)
            }
            committed.takeUnless { awaitingReplacement }
        }
        if (saved != true) {
            caller.ensureActive()
            if (isStillAllowed()) {
                if (saved == null) throw ServerSelectionWalletBusyException()
                throw IOException("The wallet changed before saving the server selection")
            }
        }
        return saved == true
    }

    private suspend fun validateServerEndpoint(
        endpoint: LightWalletEndpoint,
        isStillAllowed: () -> Boolean,
    ): ServerValidation? {
        if (lightWalletEndpointProvider.replacementForRetiredEndpoint(endpoint) != null) {
            val message = application.getString(DesignR.string.choose_server_retired)
            return ServerValidation.InValid(IllegalArgumentException(message))
        }
        return walletTransport.whileOperating {
            if (!isStillAllowed()) return@whileOperating null
            val synchronizer =
                walletTransport.current(synchronizerProvider, waitForInitial = false)
                    ?: throw ServerSelectionWalletBusyException()
            if (isStillAllowed()) synchronizer.validateServerEndpoint(application, endpoint) else null
        }
    }
}

internal class ServerSelectionWalletBusyException : IOException("A wallet operation is still running")
