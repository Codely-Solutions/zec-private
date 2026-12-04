package co.electriccoin.zcash.receive

enum class ReceiveReceiver {
    SHIELDED,
    TRANSPARENT
}

enum class ReceiveAction {
    EXPAND,
    HELP,
    COPY,
    QR,
    REQUEST
}

data class ReceiveAddressRow(
    val receiver: ReceiveReceiver,
    val address: String,
    val isExpanded: Boolean,
) {
    val isShielded: Boolean get() = receiver == ReceiveReceiver.SHIELDED
}

data class ReceiveAddresses(
    val shielded: String,
    val transparent: String?,
    val selection: ReceiveReceiver = ReceiveReceiver.SHIELDED,
) {
    fun rows(): List<ReceiveAddressRow> = buildList {
        val shieldedExpanded = selection == ReceiveReceiver.SHIELDED || transparent == null
        add(ReceiveAddressRow(ReceiveReceiver.SHIELDED, shielded, shieldedExpanded))
        transparent?.let {
            add(ReceiveAddressRow(ReceiveReceiver.TRANSPARENT, it, selection == ReceiveReceiver.TRANSPARENT))
        }
    }
}

internal fun compactAddress(address: String): String =
    if (address.length <= ADDRESS_EDGE_LENGTH * 2) {
        address
    } else {
        "${address.take(ADDRESS_EDGE_LENGTH)}...${address.takeLast(ADDRESS_EDGE_LENGTH)}"
    }

private const val ADDRESS_EDGE_LENGTH = 10
