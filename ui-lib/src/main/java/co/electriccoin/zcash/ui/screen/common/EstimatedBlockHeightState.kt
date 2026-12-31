package co.electriccoin.zcash.ui.screen.common

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle

data class EstimatedBlockHeightState(
    val title: StringResource?,
    val subtitle: StringResource = stringRes(R.string.restoreWallet_birthday_estimated_title),
    val message: StyledStringResource = stringRes(R.string.restoreWallet_birthday_estimated_info).withStyle(),
    val logo: Int?,
    val blockHeightText: StringResource,
    val onBack: () -> Unit,
    val dialogButton: IconButtonState,
    val copyButton: ButtonState,
    val primaryButton: ButtonState,
)

internal fun copyHeightButton(height: Long, copy: (String) -> Unit) =
    ButtonState(
        text = stringRes(co.electriccoin.zcash.ui.design.R.string.receive_copy),
        icon = R.drawable.ic_copy,
        onClick = { copy(height.toString()) },
    )
