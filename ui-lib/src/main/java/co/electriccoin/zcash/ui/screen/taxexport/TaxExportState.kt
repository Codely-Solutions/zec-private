package co.electriccoin.zcash.ui.screen.taxexport

import co.electriccoin.zcash.ui.common.usecase.exportYears
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource

data class TaxExportState(
    val text: StringResource,
    val exportButton: ButtonState,
    val onBack: () -> Unit,
    val error: StringResource? = null,
    val partialButton: ButtonState? = null,
    val years: () -> IntRange = { exportYears },
    val year: Int = (years().last - 1).coerceAtLeast(years().first),
    val onYear: (Int) -> Unit = {},
)
