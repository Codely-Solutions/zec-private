package co.electriccoin.zcash.ui.common.model

import java.math.BigDecimal

internal val SWAP_SLIPPAGE_RANGE = BigDecimal.ZERO..BigDecimal("30")

enum class SwapMode {
    EXACT_INPUT,
    EXACT_OUTPUT,
    FLEX_INPUT,
}
