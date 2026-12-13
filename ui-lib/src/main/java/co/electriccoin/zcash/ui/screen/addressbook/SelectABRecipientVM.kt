package co.electriccoin.zcash.ui.screen.addressbook

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SelectABRecipientVM(
    private val args: SelectABRecipientArgs,
    private val entryId: String,
    getAddressBookContacts: GetABContactsUseCase,
    getWalletAccountsUseCase: GetWalletAccountsUseCase,
    private val prefillSend: PrefillSendUseCase,
    private val preparePaymentReview: PreparePaymentReviewUseCase,
    private val navigationRouter: NavigationRouter,
    private val observeAccountIcon: ObserveAccountIconUseCase,
) : ViewModel() {
    val state =
        combine(
            getAddressBookContacts.observe(zcashContactsOnly = true),
            getWalletAccountsUseCase.observe(),
            observeAccountIcon.observeAll()
        ) { contacts, accounts, colors ->
            if (accounts != null && accounts.size > 1) {
                createStateWithAccounts(contacts, accounts, colors)
            } else {
                createStateWithoutAccounts(contacts)
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createStateWithoutAccounts(contacts = null)
            )

    @Suppress("SpreadOperator")
    private fun createStateWithAccounts(
        contacts: List<EnhancedABContact>?,
        accounts: List<WalletAccount>,
        colors: Map<AccountUuid, Color>,
    ): AddressBookState {
        val accountItems =
            listOf(
                AddressBookItem.Title(stringRes(R.string.accounts_addressBook_your)),
                *accounts
                    .filter { !it.isSelected }
                    .map { account ->
                        AddressBookItem.Contact(
                            ContactListItemState(
                                bigIcon = observeAccountIcon.iconOf(colors, account),
                                smallIcon = null,
                                isShielded = false,
                                name = account.name,
                                address =
                                    stringResByAddress(
                                        "${account.unifiedAddress.take(ADDRESS_MAX_LENGTH)}..."
                                    ),
                                onClick = { selectRecipient(account.unifiedAddress) }
                            )
                        )
                    }.toTypedArray()
            )

        val addressBookItems =
            if (contacts.isNullOrEmpty()) {
                listOf(AddressBookItem.Empty)
            } else {
                listOf(
                    AddressBookItem.Title(stringRes(R.string.accounts_addressBook_contacts)),
                    *contacts
                        .map { contact ->
                            AddressBookItem.Contact(
                                ContactListItemState(
                                    bigIcon = getContactInitials(contact),
                                    smallIcon = null,
                                    isShielded = false,
                                    name = stringRes(contact.name),
                                    address = stringResByAddress(contact.address),
                                    onClick = { selectRecipient(contact.address) }
                                )
                            )
                        }.toTypedArray()
                )
            }

        return AddressBookState(
            isLoading = contacts == null,
            items = accountItems + addressBookItems,
            onBack = ::onBack,
            manualButton =
                ButtonState(
                    onClick = ::onAddContactManuallyClick,
                    text = stringRes(R.string.addressBook_manualEntry)
                ),
            scanButton =
                ButtonState(
                    onClick = ::onScanContactClick,
                    text = stringRes(R.string.addressBook_scanAddress)
                ),
            title = stringRes(R.string.addressBook_selectRecipient),
            info = null
        )
    }

    private fun createStateWithoutAccounts(contacts: List<EnhancedABContact>?): AddressBookState =
        AddressBookState(
            isLoading = contacts == null,
            items =
                contacts
                    ?.map { contact ->
                        AddressBookItem.Contact(
                            ContactListItemState(
                                bigIcon = getContactInitials(contact),
                                smallIcon = null,
                                isShielded = false,
                                name = stringRes(contact.name),
                                address = stringResByAddress(contact.address),
                                onClick = { selectRecipient(contact.address) },
                            )
                        )
                    }.orEmpty(),
            onBack = ::onBack,
            manualButton =
                ButtonState(
                    onClick = ::onAddContactManuallyClick,
                    text = stringRes(R.string.addressBook_manualEntry)
                ),
            scanButton =
                ButtonState(
                    onClick = ::onScanContactClick,
                    text = stringRes(R.string.addressBook_scanAddress)
                ),
            title = stringRes(R.string.addressBook_selectRecipient),
            info = null
        )

    private fun selectRecipient(address: String) {
        val permit = preparePaymentReview.captureWalletOwner() ?: return
        navigate(permit) {
            prefillSend.forExistingSend(args.sendEntryId, PrefillSendData.RecipientOnly(address), permit)
            NavigationCommand.Back
        }
    }

    private fun getContactInitials(contact: EnhancedABContact): ImageResource =
        imageRes(
            contact.name
                .split(" ")
                .mapNotNull { part ->
                    part.takeIf { it.isNotEmpty() }?.first()?.toString()
                }.take(2)
                .joinToString(separator = "")
        )

    private fun onBack() = navigate { NavigationCommand.Back }

    private fun onAddContactManuallyClick() =
        navigate { NavigationCommand.Forward(listOf(AddZashiABContactArgs(null))) }

    private fun onScanContactClick() =
        navigate { NavigationCommand.Forward(listOf(ScanArgs(ScanFlow.ADDRESS_BOOK))) }

    private fun navigate(isStillAllowed: () -> Boolean = { true }, command: () -> NavigationCommand) {
        val ownsVisit = navigationRouter.captureForegroundAction(entryId) ?: return
        viewModelScope.launch {
            navigationRouter.commitFrom(entryId, { ownsVisit() && isStillAllowed() }, buildCommand = command)
        }
    }
}
