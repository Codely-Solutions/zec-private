package co.electriccoin.zcash.ui.screen.common

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.YearMonthWheelConfirmation
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.time.toKotlinInstant

data class BirthdayPickerState(
    val title: StringResource?,
    val subtitle: StringResource = stringRes(R.string.restoreWallet_birthday_estimateDate_title),
    val message: StringResource,
    val logo: Int?,
    val selection: YearMonth,
    val onYearMonthChange: (YearMonth) -> Unit,
    val primaryButton: ButtonState,
    val wheelConfirmation: YearMonthWheelConfirmation,
    val confirmSelection: (isStillSelected: () -> Boolean) -> Unit,
    val secondaryButton: ButtonState?,
    val dialogButton: IconButtonState?,
    val onBack: () -> Unit,
    val secondaryButtonTestTag: String? = null,
)

// The first payment may have arrived in another time zone. Start at the earliest civil midnight.
internal fun YearMonth.recoveryStart() =
    atDay(1).atStartOfDay().toInstant(ZoneOffset.of("+14:00")).toKotlinInstant()
