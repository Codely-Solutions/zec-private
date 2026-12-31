package co.electriccoin.zcash.ui.screen.contact

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.PickerState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

data class ABContactState(
    val info: IconButtonState?,
    val title: StringResource,
    val walletAddress: TextFieldState,
    val contactName: TextFieldState,
    val chain: PickerState?,
    val negativeButton: ButtonState?,
    val positiveButton: ButtonState,
    val onBack: () -> Unit,
    val operationError: StringResource? = null,
)

internal fun newContactForm(
    address: TextFieldState,
    name: TextFieldState,
    save: ButtonState,
    chain: PickerState?,
    error: StringResource?,
    onBack: () -> Unit,
) = ABContactState(
    info = null,
    title = stringRes(R.string.addressBook_addNewContact),
    walletAddress = address.copy(isEnabled = address.isEnabled && !save.isLoading),
    contactName = name.copy(isEnabled = name.isEnabled && !save.isLoading),
    chain = chain?.copy(isEnabled = chain.isEnabled && !save.isLoading),
    negativeButton = null,
    positiveButton = save,
    operationError = error,
    onBack = onBack,
)
