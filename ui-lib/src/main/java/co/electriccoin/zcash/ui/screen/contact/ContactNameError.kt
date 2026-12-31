package co.electriccoin.zcash.ui.screen.contact

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.ValidateContactNameResult
import co.electriccoin.zcash.ui.common.usecase.ValidateGenericABContactNameUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

internal suspend fun ValidateGenericABContactNameUseCase.contactNameError(
    name: String,
    original: EnhancedABContact? = null,
): StringResource? = when {
    name.isEmpty() -> null
    name.isBlank() -> stringRes(R.string.addressBook_error_nameRequired)
    else -> when (invoke(name, original)) {
        ValidateContactNameResult.TooLong -> stringRes(R.string.addressBook_error_nameLength)
        ValidateContactNameResult.NotUnique -> stringRes(R.string.addressBook_error_nameExists)
        ValidateContactNameResult.Valid -> null
    }
}
