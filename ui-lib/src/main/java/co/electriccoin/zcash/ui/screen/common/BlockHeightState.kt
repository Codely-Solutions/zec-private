package co.electriccoin.zcash.ui.screen.common

import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.InnerTextFieldState
import co.electriccoin.zcash.ui.design.component.TextSelection
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

data class BlockHeightState(
    val title: StringResource?,
    val subtitle: StringResource = stringRes(R.string.recoveryPhraseDisplay_birthdayTitle),
    val message: StringResource = stringRes(R.string.walletBirthdayHeightSubtitle),
    val logo: Int?,
    val textFieldTitle: StringResource = stringRes(R.string.restoreWallet_birthday_title),
    val textFieldHint: StringResource = stringRes(R.string.restoreWallet_birthday_placeholder),
    val textFieldNote: StringResource = stringRes(R.string.restoreWallet_birthday_fieldInfo),
    val blockHeight: NumberTextFieldState,
    val primaryButton: ButtonState,
    val secondaryButton: ButtonState?,
    val dialogButton: IconButtonState?,
    val onBack: () -> Unit,
    val primaryButtonTestTag: String? = null,
    val blockHeightFieldTestTag: String? = null,
    val earliestHeightButton: ButtonState? = null,
)

// The SDK accepts unsigned 32-bit heights. Never truncate a decimal or wrap a pasted value.
internal fun NumberTextFieldInnerState.birthdayHeight(): Long? {
    if (innerTextFieldState.value.isEmpty()) return null
    val height = try {
        amount?.longValueExact()
    } catch (_: ArithmeticException) {
        null
    }
    return height?.takeIf { it in VersionInfo.NETWORK.saplingActivationHeight.value..UInt.MAX_VALUE.toLong() }
}

internal fun NumberTextFieldInnerState.heightField(
    isEnabled: Boolean = true,
    onValueChange: (NumberTextFieldInnerState) -> Unit,
) = NumberTextFieldState(
    innerState = this,
    isEnabled = isEnabled,
    explicitError = if (!innerTextFieldState.value.isEmpty() && birthdayHeight() == null) {
        stringRes(
            R.string.restoreWallet_birthday_invalid,
            VersionInfo.NETWORK.saplingActivationHeight.value.toString(),
            UInt.MAX_VALUE.toString()
        )
    } else {
        null
    },
    onValueChange = onValueChange,
)

internal fun earliestHeightButton(
    height: Long?,
    enabled: Boolean = true,
    onChange: (NumberTextFieldInnerState) -> Unit,
): ButtonState {
    val earliest = VersionInfo.NETWORK.saplingActivationHeight.value
    return ButtonState(
        text = stringRes(R.string.restore_earliest_height),
        style = ButtonStyle.TERTIARY,
        isEnabled = enabled && height != earliest,
        onClick = {
            val amount = earliest.toBigDecimal()
            onChange(
                NumberTextFieldInnerState(
                    innerTextFieldState = InnerTextFieldState(stringRes(earliest.toString()), TextSelection.End),
                    amount = amount,
                    lastValidAmount = amount,
                )
            )
        },
    )
}
