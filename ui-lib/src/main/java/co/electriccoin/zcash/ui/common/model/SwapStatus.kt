package co.electriccoin.zcash.ui.common.model

enum class SwapStatus(
    val value: String
) {
    INCOMPLETE_DEPOSIT("INCOMPLETE_DEPOSIT"),
    PENDING("PENDING"),
    SUCCESS("SUCCESS"),
    REFUNDED("REFUNDED"),
    FAILED("FAILED"),
    PROCESSING("PROCESSING"),
    EXPIRED("EXPIRED");

    // Expiry and failure stop polling but do not establish that funds arrived or were returned.
    internal val isSettlement: Boolean
        get() = this == SUCCESS || this == REFUNDED

    val isTerminal: Boolean
        get() = isSettlement || this == FAILED || this == EXPIRED
}
