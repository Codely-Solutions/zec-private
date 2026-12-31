package co.electriccoin.zcash.ui.screen.addressbook

import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.util.Itemizable
import co.electriccoin.zcash.ui.design.util.StringResource
import java.text.Normalizer

data class AddressBookState(
    val info: IconButtonState?,
    val title: StringResource,
    val items: List<AddressBookItem>,
    val isLoading: Boolean,
    val onBack: () -> Unit,
    val scanButton: ButtonState,
    val manualButton: ButtonState
)

sealed interface AddressBookItem : Itemizable {
    data class Title(
        val title: StringResource
    ) : AddressBookItem {
        override val contentType = "Title"
        override val key = Empty.contentType
    }

    data class Contact(
        val fullAddress: String,
        val state: ContactListItemState
    ) : AddressBookItem {
        override val contentType = "Contact"
        override val key = Empty.contentType
    }

    data object Empty : AddressBookItem {
        override val contentType = "Empty"
        override val key = contentType
    }
}

// Fold Latin accents for name searches only. Never transform a payment address.
private val latinAccents = Regex("""(\p{sc=Latin})\p{M}+""")

private fun String.searchableName(): String {
    val folded = Normalizer.normalize(this, Normalizer.Form.NFD).replace(latinAccents, "$1")
    return Normalizer.normalize(folded, Normalizer.Form.NFC)
}

internal fun List<AddressBookItem>.matchingRecipients(
    query: String,
    resolve: (StringResource) -> String,
): List<AddressBookItem> {
    val term = query.trim()
    if (term.isEmpty()) return this
    val nameTerm = term.searchableName()
    return buildList {
        var heading: AddressBookItem.Title? = null
        for (item in this@matchingRecipients) {
            when (item) {
                is AddressBookItem.Title -> heading = item
                AddressBookItem.Empty -> heading = null
                is AddressBookItem.Contact -> {
                    if (item.fullAddress.contains(term) ||
                        resolve(item.state.name).searchableName().contains(nameTerm, ignoreCase = true) ||
                        item.state.network?.let(resolve)?.contains(term, ignoreCase = true) == true
                    ) {
                        heading?.let { add(it) }
                        heading = null
                        add(item)
                    }
                }
            }
        }
    }
}
