package co.electriccoin.zcash.ui.design.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.YearMonth

/** Checks the live wheels while their settled value is still reaching the screen state. */
@Stable
class YearMonthWheelConfirmation {
    internal var reader by mutableStateOf<((YearMonth) -> Boolean)?>(null)

    fun permits(selection: YearMonth): Boolean = reader?.invoke(selection) == true
}
