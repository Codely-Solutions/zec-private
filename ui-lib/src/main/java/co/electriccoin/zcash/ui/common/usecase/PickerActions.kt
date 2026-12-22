package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerDataState
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerState
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerDataState
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerState
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageState

internal fun SwapSlippageState.scoped(visit: PickerVisit) = copy(
    onBack = visit.guard(onBack),
    primary = primary.copy(onClick = visit.guard(primary.onClick)),
)

internal fun CurrencyConversionPickerState.scoped(visit: PickerVisit) = copy(
    onBack = visit.guard(onBack),
    data = when (val value = data) {
        is CurrencyConversionPickerDataState.Success -> value.copy(
            items = value.items.map { it.copy(onClick = visit.guard(it.onClick)) },
        )
        else -> value
    },
)

internal fun SwapAssetPickerState.scoped(visit: PickerVisit) = copy(
    onBack = visit.guard(onBack),
    data = when (val value = data) {
        is SwapAssetPickerDataState.Success -> value.copy(
            items = value.items.map { it.copy(onClick = it.onClick?.let(visit::guard)) },
        )
        else -> value
    },
)
