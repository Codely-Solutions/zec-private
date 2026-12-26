package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import kotlinx.coroutines.CancellationException

class ValidateAddressUseCase(
    private val synchronizerProvider: SynchronizerProvider
) {
    suspend operator fun invoke(address: String): RecipientAddressState =
        try {
            val sdk = synchronizerProvider.getSynchronizer()
            val type = sdk.validateAddress(address)
            RecipientAddressState(address, type, type == AddressType.Unified && sdk.isTPQAddress(address))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RecipientAddressState(address, AddressType.Invalid())
        }
}
