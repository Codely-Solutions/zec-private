package co.electriccoin.zcash.ui.screen.addressbook

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

class SelectABRecipientVM(
    getAddressBookContacts: GetABContactsUseCase,
    getWalletAccountsUseCase: GetWalletAccountsUseCase,
    private val observeAccountIcon: ObserveAccountIconUseCase,
) : ViewModel() {
    private val walletAccounts = getWalletAccountsUseCase.observe()
    internal val state =
        combine(
            getAddressBookContacts.observe(zcashContactsOnly = true),
            walletAccounts,
            observeAccountIcon.observeAll()
        ) { contacts, accounts, colors ->
            if (accounts != null && accounts.size > 1) {
                { actions: PickerActions -> createStateWithAccounts(contacts, accounts, colors, actions) }
            } else {
                { actions: PickerActions -> createStateWithoutAccounts(contacts, actions) }
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = { actions: PickerActions -> createStateWithoutAccounts(null, actions) }
            )

    @Suppress("SpreadOperator")
    private fun createStateWithAccounts(
        contacts: List<EnhancedABContact>?,
        accounts: List<WalletAccount>,
        colors: Map<AccountUuid, Color>,
        actions: PickerActions,
    ): AddressBookState {
        val accountItems =
            listOf(
                AddressBookItem.Title(stringRes(R.string.accounts_addressBook_your)),
                *accounts
                    .filter { !it.isSelected }
                    .map { account ->
                        AddressBookItem.Contact(
                            account.unifiedAddress,
                            ContactListItemState(
                                bigIcon = observeAccountIcon.iconOf(colors, account),
                                smallIcon = null,
                                isShielded = false,
                                name = account.name,
                                address = stringResByAddress(account.unifiedAddress),
                                onClick = {
                                    if (walletAccounts.value.hasRecipient(account)) actions.pick(account.unifiedAddress)
                                }
                            )
                        )
                    }.toTypedArray()
            )

        val addressBookItems =
            if (contacts == null) {
                emptyList()
            } else if (contacts.isEmpty()) {
                listOf(AddressBookItem.Empty)
            } else {
                listOf(
                    AddressBookItem.Title(stringRes(R.string.accounts_addressBook_contacts)),
                    *contacts
                        .map { contact ->
                            AddressBookItem.Contact(
                                contact.address,
                                ContactListItemState(
                                    bigIcon = getContactInitials(contact),
                                    smallIcon = null,
                                    isShielded = false,
                                    name = stringRes(contact.name),
                                    address = stringResByAddress(contact.address),
                                    onClick = { actions.pick(contact.address) }
                                )
                            )
                        }.toTypedArray()
                )
            }

        return AddressBookState(
            isLoading = contacts == null,
            items = accountItems + addressBookItems,
            onBack = actions.back,
            manualButton =
                ButtonState(
                    onClick = actions.add,
                    text = stringRes(R.string.addressBook_manualEntry)
                ),
            scanButton =
                ButtonState(
                    onClick = actions.scan,
                    text = stringRes(R.string.addressBook_scanAddress)
                ),
            title = stringRes(R.string.addressBook_selectRecipient),
            info = null
        )
    }

    private fun createStateWithoutAccounts(
        contacts: List<EnhancedABContact>?,
        actions: PickerActions,
    ): AddressBookState =
        AddressBookState(
            isLoading = contacts == null,
            items =
                contacts
                    ?.map { contact ->
                        AddressBookItem.Contact(
                            contact.address,
                            ContactListItemState(
                                bigIcon = getContactInitials(contact),
                                smallIcon = null,
                                isShielded = false,
                                name = stringRes(contact.name),
                                address = stringResByAddress(contact.address),
                                onClick = { actions.pick(contact.address) },
                            )
                        )
                    }.orEmpty(),
            onBack = actions.back,
            manualButton =
                ButtonState(
                    onClick = actions.add,
                    text = stringRes(R.string.addressBook_manualEntry)
                ),
            scanButton =
                ButtonState(
                    onClick = actions.scan,
                    text = stringRes(R.string.addressBook_scanAddress)
                ),
            title = stringRes(R.string.addressBook_selectRecipient),
            info = null
        )

    private fun getContactInitials(contact: EnhancedABContact): ImageResource =
        imageRes(
            contact.name
                .split(" ")
                .mapNotNull { part ->
                    part.takeIf { it.isNotEmpty() }?.first()?.toString()
                }.take(2)
                .joinToString(separator = "")
        )
}

// An account can disappear or rotate its address before the picker redraws.
internal fun List<WalletAccount>?.hasRecipient(displayed: WalletAccount): Boolean =
    this?.any {
        !it.isSelected && it.sdkAccount.accountUuid == displayed.sdkAccount.accountUuid &&
            it.unifiedAddress == displayed.unifiedAddress
    } == true
