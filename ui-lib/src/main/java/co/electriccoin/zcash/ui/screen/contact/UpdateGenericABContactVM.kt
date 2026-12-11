package co.electriccoin.zcash.ui.screen.contact

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.ABContactSaveResult
import co.electriccoin.zcash.ui.common.usecase.ContactAddressValidationResult
import co.electriccoin.zcash.ui.common.usecase.DeleteABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.GetABContactByIdUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.common.usecase.UpdateABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateContactNameResult
import co.electriccoin.zcash.ui.common.usecase.ValidateGenericABContactNameUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSwapABContactAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateZashiABContactAddressUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.PickerState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.combine
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ErrorState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class UpdateGenericABContactVM(
    blockchainProvider: BlockchainProvider,
    private val args: UpdateABContactTarget,
    private val validateGenericABContactName: ValidateGenericABContactNameUseCase,
    private val updateContact: UpdateABContactUseCase,
    private val deleteContact: DeleteABContactUseCase,
    private val getContactByAddress: GetABContactByIdUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToSelectSwapBlockchain: NavigateToSelectSwapBlockchainUseCase,
    private val validateZashiABContactAddress: ValidateZashiABContactAddressUseCase,
    private val validateSwapABContactAddress: ValidateSwapABContactAddressUseCase,
) : ViewModel() {
    private val zcashBlockchain = blockchainProvider.getZcashBlockchain()

    private val originalContact = MutableStateFlow<EnhancedABContact?>(null)
    private val _contactUnavailable = MutableStateFlow(false)
    internal val contactUnavailable = _contactUnavailable.asStateFlow()
    private val contactAddress = MutableStateFlow("")
    private val contactName = MutableStateFlow("")
    private val selectedBlockchain = MutableStateFlow<SwapBlockchain?>(null)

    private val isUpdatingContact = MutableStateFlow(false)
    private val isDeletingContact = MutableStateFlow(false)

    private val refusedGiftCardLink = RefusedGiftCardLinkAddress()

    private val _dialogState = MutableStateFlow<ErrorState?>(null)
    val dialogState = _dialogState.asStateFlow()

    private val blockChainPickerState =
        combine(selectedBlockchain, originalContact) { blockchain, contact ->
            PickerState(
                bigIcon = blockchain?.chainIcon,
                smallIcon = null,
                text = blockchain?.chainName,
                isEnabled = blockchain != zcashBlockchain || contact.keepsExplicitZec(blockchain),
                placeholder = stringRes(co.electriccoin.zcash.ui.design.R.string.general_select),
                onClick = ::onBlockchainClick,
            )
        }

    private val addressZashiValidation =
        combine(contactAddress, originalContact, selectedBlockchain) { address, contact, blockchain ->
            if (address.isEmpty() || contact == null || contact.keepsExplicitZec(blockchain)) {
                null
            } else {
                validateZashiABContactAddress(address, contact)
            }
        }

    private val addressSwapValidation =
        validateSwapABContactAddress.observe(contactAddress, selectedBlockchain, originalContact)

    private val addressValidation =
        combine(
            addressZashiValidation,
            addressSwapValidation,
            selectedBlockchain,
            originalContact,
        ) {
            zashiValidation,
            swapValidation,
            blockchain,
            contact,
            ->
            val validation =
                when {
                    swapValidation == ContactAddressValidationResult.GiftCardLink -> swapValidation
                    blockchain == null -> zashiValidation
                    blockchain == zcashBlockchain && !contact.keepsExplicitZec(blockchain) -> zashiValidation
                    else -> swapValidation
                }
            when (validation) {
                ContactAddressValidationResult.Unavailable -> {
                    stringRes(R.string.contact_error_addressCheckUnavailable)
                }

                ContactAddressValidationResult.Invalid -> {
                    stringRes(R.string.send_error_invalidAddress)
                }

                ContactAddressValidationResult.NotUnique -> {
                    if (blockchain == null || blockchain == zcashBlockchain) {
                        stringRes(R.string.contact_address_error_not_unique)
                    } else {
                        stringRes(R.string.contact_chain_address_error_not_unique)
                    }
                }

                ContactAddressValidationResult.GiftCardLink -> {
                    stringRes(R.string.contact_error_giftCardLink)
                }

                ContactAddressValidationResult.Valid -> {
                    null
                }

                null -> {
                    null
                }
            }
        }

    private val addressState =
        refusedGiftCardLink.withAddressError(contactAddress, addressValidation) { address, contactAddressError ->
            TextFieldState(
                value = stringRes(address),
                error = contactAddressError,
                onValueChange = ::onAddressChange
            )
        }

    private val nameError =
        combine(contactName, originalContact) { name, contact ->
            if (name.isEmpty() || contact == null) {
                null
            } else {
                when (validateGenericABContactName(name = name, exclude = contact)) {
                    ValidateContactNameResult.TooLong -> {
                        stringRes(R.string.addressBook_error_nameLength)
                    }

                    ValidateContactNameResult.NotUnique -> {
                        stringRes(R.string.addressBook_error_nameExists)
                    }

                    ValidateContactNameResult.Valid -> {
                        null
                    }
                }
            }
        }

    private val nameState =
        combine(contactName, nameError) { name, contactNameError ->
            TextFieldState(
                value = stringRes(name),
                error = contactNameError,
                onValueChange = { newValue ->
                    contactName.update { newValue }
                }
            )
        }

    private val updateButtonState =
        combine(
            addressState,
            nameState,
            isUpdatingContact,
            originalContact,
            selectedBlockchain
        ) {
            address,
            name,
            isUpdatingContact,
            contact,
            blockchain
            ->
            val nameChanged = contactName.value.trim() != contact?.name
            val addressChanged = contactAddress.value.trim() != contact?.address
            val blockchainChanged =
                if (contact?.blockchain == null) {
                    blockchain != zcashBlockchain
                } else {
                    blockchain != contact.blockchain
                }
            ButtonState(
                text = stringRes(R.string.general_save),
                isEnabled =
                    address.error == null &&
                        name.error == null &&
                        contactAddress.value.isNotEmpty() &&
                        contactName.value.isNotEmpty() &&
                        (nameChanged || addressChanged || blockchainChanged),
                onClick = { onUpdateButtonClick() },
                isLoading = isUpdatingContact,
                hapticFeedbackType = HapticFeedbackType.Confirm
            )
        }

    private val deleteButtonState =
        isDeletingContact.map { isDeletingContact ->
            ButtonState(
                text = stringRes(R.string.general_delete),
                onClick = ::onDeleteButtonClick,
                isLoading = isDeletingContact,
                hapticFeedbackType = HapticFeedbackType.Confirm
            )
        }

    val state =
        combine(
            addressState,
            nameState,
            updateButtonState,
            deleteButtonState,
            refusedGiftCardLink.storageError,
            blockChainPickerState,
        ) { address, name, saveButton, deleteButton, storageError, blockchainPicker ->
            ABContactState(
                info = null,
                title = stringRes(R.string.update_contact_title),
                walletAddress = address,
                contactName = name,
                chain = blockchainPicker,
                negativeButton = deleteButton,
                positiveButton = saveButton,
                operationError = storageError,
                onBack = ::onBack
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    init {
        viewModelScope.launch {
            val contact = when (args) {
                is UpdateGenericABContactArgs -> getContactByAddress(address = args.address, chain = args.chain)
                is UpdateABContactByIdentityArgs -> getContactByAddress(args.identity)
            }
            if (contact == null) {
                _contactUnavailable.value = true
                return@launch
            }
            contactAddress.value = contact.address
            contactName.value = contact.name
            originalContact.value = contact
            selectedBlockchain.value = contact.blockchain ?: zcashBlockchain
        }
    }

    private fun EnhancedABContact?.keepsExplicitZec(blockchain: SwapBlockchain?): Boolean =
        this?.contact?.chain.equals(zcashBlockchain.chainTicker, ignoreCase = true) &&
            (blockchain == null || blockchain.chainTicker.equals(zcashBlockchain.chainTicker, ignoreCase = true))

    private fun onAddressChange(newValue: String) =
        viewModelScope.launch {
            contactAddress.update { newValue.trim() }

            val original = originalContact.value
            if (original.keepsExplicitZec(selectedBlockchain.value)) return@launch
            val validation = validateZashiABContactAddress(newValue, original)
            if (validation == ContactAddressValidationResult.Valid ||
                validation == ContactAddressValidationResult.NotUnique
            ) {
                selectedBlockchain.update { zcashBlockchain }
            } else if (selectedBlockchain.value == zcashBlockchain) {
                selectedBlockchain.update { null }
            }
        }

    internal fun onBack() {
        if (!isUpdatingContact.value && !isDeletingContact.value) navigationRouter.back()
    }

    internal fun onUpdateButtonClick(origin: ContactSaveOrigin? = null) =
        viewModelScope.launch {
            val selectedBlockchain = selectedBlockchain.value
            if (isDeletingContact.value || isUpdatingContact.value || selectedBlockchain == null) return@launch
            originalContact.value?.let { original ->
                isUpdatingContact.update { true }
                try {
                    val address = contactAddress.value
                    val chain = original.contact.chain.takeIf {
                        it.equals(selectedBlockchain.chainTicker, ignoreCase = true)
                    } ?: selectedBlockchain.takeIf { it != zcashBlockchain }?.chainTicker
                    val result =
                        updateContact(
                            contact = original,
                            name = contactName.value,
                            address = address,
                            chain = chain,
                            origin = origin,
                        )
                    refusedGiftCardLink.onSaveResult(address, result)
                } finally {
                    isUpdatingContact.update { false }
                }
            }
        }

    private fun onDeleteButtonClick() {
        if (_dialogState.value != null) {
            _dialogState.value = null
        } else {
            _dialogState.value =
                ErrorState(
                    title = stringRes(R.string.deleteWallet_sheet_title),
                    message = stringRes(R.string.addressBook_alert_message),
                    positive =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_confirm),
                            onClick = ::onDeleteConfirmed
                        ),
                    negative =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                            onClick = ::onDeleteCancelled
                        ),
                    onBack = { _dialogState.value = null }
                )
        }
    }

    private fun onDeleteConfirmed() =
        viewModelScope.launch {
            _dialogState.value = null
            if (isDeletingContact.value || isUpdatingContact.value) return@launch
            originalContact.value?.let {
                isDeletingContact.update { true }
                val result = deleteContact(it)
                refusedGiftCardLink.storageError.value =
                    if (result == ABContactSaveResult.StorageFailure) {
                        stringRes(R.string.contact_error_deleteFailed)
                    } else {
                        null
                    }
                isDeletingContact.update { false }
            }
        }

    private fun onDeleteCancelled() {
        _dialogState.value = null
    }

    private fun onBlockchainClick() =
        viewModelScope.launch {
            val result = navigateToSelectSwapBlockchain()
            if (result != null) {
                selectedBlockchain.update { result }
            }
        }
}
