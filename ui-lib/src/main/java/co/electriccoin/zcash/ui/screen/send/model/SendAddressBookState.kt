package co.electriccoin.zcash.ui.screen.send.model

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import co.electriccoin.zcash.ui.R

data class SendAddressBookState(
    val mode: Mode,
    val isHintVisible: Boolean,
    val onButtonClick: () -> Unit
) {
    enum class Mode(
        @field:DrawableRes val icon: Int,
        @field:StringRes val contentDescription: Int,
    ) {
        PICK_FROM_ADDRESS_BOOK(R.drawable.send_address_book, R.string.send_address_book_content_description),
        ADD_TO_ADDRESS_BOOK(R.drawable.send_address_book_plus, R.string.addressBook_addNewContact),
    }
}
