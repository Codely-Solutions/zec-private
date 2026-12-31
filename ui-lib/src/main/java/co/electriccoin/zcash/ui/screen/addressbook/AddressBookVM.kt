package co.electriccoin.zcash.ui.screen.addressbook

import java.text.BreakIterator
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.screen.contact.AddGenericABContactArgs
import co.electriccoin.zcash.ui.common.model.navigationIdentity
import co.electriccoin.zcash.ui.screen.contact.UpdateABContactByIdentityArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AddressBookVM(
    getAddressBookContacts: GetABContactsUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToScanGenericAddressUseCase: NavigateToScanGenericAddressUseCase
) : ViewModel() {
    internal val contacts =
        getAddressBookContacts
            .observe(zcashContactsOnly = false)
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
                initialValue = null
            )

    internal fun render(contacts: List<EnhancedABContact>?, visit: PickerVisit) =
        AddressBookState(
            isLoading = contacts == null,
            items =
                contacts
                    ?.map { contact ->
                        contact.row(visit.guard { onContactClick(contact, visit) })
                    }.orEmpty(),
            onBack = visit.guard { onBack(visit) },
            manualButton =
                ButtonState(
                    onClick = visit.guard { onAddContactManuallyClick(visit) },
                    text = stringRes(R.string.addressBook_manualEntry)
                ),
            scanButton =
                ButtonState(
                    onClick = visit.guard { onScanContactClick() },
                    text = stringRes(R.string.addressBook_scanAddress)
                ),
            title = stringRes(R.string.addressBook_title),
            info = null
        )

    private fun onBack(visit: PickerVisit) =
        navigationRouter.navigateFromVisit(visit.entryId, visit.current) { NavigationCommand.Back }

    private fun onContactClick(contact: EnhancedABContact, visit: PickerVisit) {
        val current = { visit.current() && contacts.value?.contains(contact) == true }
        navigationRouter.navigateFromVisit(visit.entryId, current) {
            NavigationCommand.Forward(listOf(UpdateABContactByIdentityArgs(contact.contact.navigationIdentity)))
        }
    }

    private fun onAddContactManuallyClick(visit: PickerVisit) {
        navigationRouter.navigateFromVisit(visit.entryId, visit.current) {
            NavigationCommand.Forward(listOf(AddGenericABContactArgs(null)))
        }
    }

    private fun onScanContactClick() =
        viewModelScope.launch {
            navigateToScanGenericAddressUseCase.openContact { AddGenericABContactArgs(address = it.address) }
        }
}

const val ADDRESS_MAX_LENGTH = 20

private fun String.contactInitials(): String {
    val characters = BreakIterator.getCharacterInstance()
    return splitToSequence(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { word ->
        characters.setText(word)
        word.substring(0, characters.next())
    }
}

internal fun EnhancedABContact.row(onClick: () -> Unit) =
    AddressBookItem.Contact(
        address,
        ContactListItemState(
            bigIcon = imageRes(name.contactInitials()),
            smallIcon = blockchain?.chainIcon,
            isShielded = false,
            name = stringRes(name),
            address = stringResByAddress(address),
            network = blockchain?.chainName ?: stringRes("Zcash"),
            onClick = onClick,
        )
    )
