package co.electriccoin.zcash.ui.common.model

import java.math.BigDecimal

internal val SWAP_SLIPPAGE_RANGE = BigDecimal.ZERO..BigDecimal("30")
private const val BASIS_POINT_DECIMAL_PLACES = 2

internal fun BigDecimal.toSwapSlippageBpsOrNull(): Int? =
    takeIf { it in SWAP_SLIPPAGE_RANGE && it.stripTrailingZeros().scale() <= BASIS_POINT_DECIMAL_PLACES }
        ?.movePointRight(BASIS_POINT_DECIMAL_PLACES)
        ?.intValueExact()

enum class SwapMode {
    EXACT_INPUT,
    EXACT_OUTPUT,
    FLEX_INPUT,
}
