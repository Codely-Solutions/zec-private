package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull

class ValidateAddressUseCase(
    private val synchronizerProvider: SynchronizerProvider
) {
    suspend operator fun invoke(address: String): RecipientAddressState =
        runCatchingWhileActive {
            withTimeoutOrNull(10.seconds) { validate(address) }
        }.getOrNull() ?: RecipientAddressState(address, AddressType.Invalid(), checkUnavailable = true)

    private suspend fun validate(address: String): RecipientAddressState {
        val sdk = synchronizerProvider.getSynchronizer()
        val type = sdk.validateAddress(address)
        val unified = type == AddressType.Unified
        val pqOnly = unified && sdk.isTPQAddress(address)
        val lacksShieldedReceiver = unified && (pqOnly || !sdk.canReceiveMemo(address))
        check(synchronizerProvider.isCurrentSynchronizer(sdk) && !synchronizerProvider.isAwaitingReplacement(sdk))
        return RecipientAddressState(address, type, isPqOnly = pqOnly, lacksShieldedReceiver = lacksShieldedReceiver)
    }
}
