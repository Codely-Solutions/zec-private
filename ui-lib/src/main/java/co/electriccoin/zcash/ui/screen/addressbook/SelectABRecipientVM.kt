package co.electriccoin.zcash.ui.screen.addressbook

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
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
            observeAccountIcon.observeAll(),
            ::RecipientRows,
        ).flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), RecipientRows())

    internal fun render(rows: RecipientRows, actions: PickerActions): AddressBookState {
        val recipients = rows.accounts.eligibleRecipients()
        val items = buildList {
            if (recipients.isNotEmpty()) {
                add(AddressBookItem.Title(stringRes(R.string.accounts_addressBook_your)))
                recipients.forEach { add(walletRow(it, rows.colors, actions)) }
                when {
                    rows.contacts == null -> Unit
                    rows.contacts.isEmpty() -> add(AddressBookItem.Empty)
                    else -> add(AddressBookItem.Title(stringRes(R.string.accounts_addressBook_contacts)))
                }
            }
            rows.contacts.orEmpty().forEach { contact ->
                add(contact.row {
                    if (state.value.contacts?.contains(contact) == true) actions.pick(contact.address)
                })
            }
        }
        return AddressBookState(
            isLoading = rows.contacts == null,
            items = items,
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

    private fun walletRow(account: WalletAccount, colors: Map<AccountUuid, Color>, actions: PickerActions) =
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
                },
            )
        )
}

internal class RecipientRows(
    val contacts: List<EnhancedABContact>? = null,
    val accounts: List<WalletAccount>? = null,
    val colors: Map<AccountUuid, Color> = emptyMap(),
)

private fun List<WalletAccount>?.eligibleRecipients() =
    this?.takeIf { it.count { row -> row.isSelected } == 1 }?.filterNot { it.isSelected }.orEmpty()

// An account can disappear or rotate its address before the picker redraws.
internal fun List<WalletAccount>?.hasRecipient(displayed: WalletAccount): Boolean =
    eligibleRecipients().any {
        it.sdkAccount.accountUuid == displayed.sdkAccount.accountUuid &&
            it.unifiedAddress == displayed.unifiedAddress
    }
