package co.electriccoin.zcash.ui.screen.receive

import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.receive.ReceiveAddressRow
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource

internal sealed interface ReceiveState {
    val onBack: () -> Unit

    data class Loading(override val onBack: () -> Unit) : ReceiveState

    data class Ready(
        val addresses: ReceiveAddresses,
        val icon: ImageResource,
        val shieldedTitle: StringResource,
        val transparentTitle: StringResource,
        val isSoftwareAccount: Boolean,
        val onAction: (ReceiveAddressRow, ReceiveAction) -> Unit,
        override val onBack: () -> Unit,
    ) : ReceiveState
}
