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
    private val explicitBlockchain = MutableStateFlow(false)
    private val pendingClassification = MutableStateFlow<String?>(null)
    private var pickedBlockchain = false

    private val isUpdatingContact = MutableStateFlow(false)
    private val isDeletingContact = MutableStateFlow(false)

    private val refusedGiftCardLink = RefusedGiftCardLinkAddress()

    private val _dialogState = MutableStateFlow<ErrorState?>(null)
    val dialogState = _dialogState.asStateFlow()
    private var deleteRequest: DeleteRequest? = null

    private val blockChainPickerState =
        combine(selectedBlockchain, explicitBlockchain, isUpdatingContact, isDeletingContact) {
            blockchain, explicit, updating, deleting ->
            PickerState(
                bigIcon = blockchain?.chainIcon,
                smallIcon = null,
                text = blockchain?.chainName,
                isEnabled = !updating && !deleting && (blockchain != zcashBlockchain || explicit),
                placeholder = stringRes(co.electriccoin.zcash.ui.design.R.string.general_select),
                onClick = ::onBlockchainClick,
            )
        }

    private val addressZashiValidation =
        validateZashiABContactAddress.observe(
            combine(contactAddress, explicitBlockchain, pendingClassification) { address, explicit, pending ->
                if (!explicit || address == pending) address else ""
            },
            originalContact,
            requireOriginal = true,
        ).map { (address, validation) ->
            if (address == contactAddress.value && pendingClassification.value == address) {
                applyAddressClassification(address, validation)
            }
            validation
        }

    private val addressSwapValidation =
        validateSwapABContactAddress.observe(
            contactAddress,
            combine(selectedBlockchain, explicitBlockchain) { blockchain, explicit -> blockchain.takeIf { explicit } },
            originalContact,
            requireOriginal = true,
        )

    private val addressValidation =
        combine(
            addressZashiValidation,
            addressSwapValidation,
            selectedBlockchain,
            explicitBlockchain,
            pendingClassification,
        ) {
            zashiValidation,
            swapValidation,
            blockchain,
            explicit,
            pending,
            ->
            val validation =
                when {
                    swapValidation == ContactAddressValidationResult.GiftCardLink -> swapValidation
                    pending != null && zashiValidation == ContactAddressValidationResult.Unavailable -> zashiValidation
                    blockchain == null || !explicit -> zashiValidation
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
                    if (canEditDraft()) contactName.value = newValue
                }
            )
        }

    private val updateButtonState =
        combine(
            addressState,
            nameState,
            isUpdatingContact,
            originalContact,
            selectedBlockchain,
            pendingClassification,
        ) {
            address,
            name,
            isUpdatingContact,
            contact,
            blockchain,
            pending,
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
                    contact != null && blockchain != null && pending == null && !isUpdatingContact &&
                        address.error == null &&
                        name.error == null &&
                        contactAddress.value.isNotEmpty() &&
                        contactName.value.isNotBlank() &&
                        (nameChanged || addressChanged || blockchainChanged),
                onClick = { onUpdateButtonClick() },
                isLoading = isUpdatingContact,
                hapticFeedbackType = HapticFeedbackType.Confirm
            )
        }

    private val deleteButtonState =
        combine(isDeletingContact, isUpdatingContact, originalContact) { deleting, updating, contact ->
            ButtonState(
                text = stringRes(R.string.general_delete),
                isEnabled = contact != null && !deleting && !updating,
                onClick = { onDeleteButtonClick() },
                isLoading = deleting,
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
                walletAddress = address.copy(isEnabled = !saveButton.isLoading && !deleteButton.isLoading),
                contactName = name.copy(isEnabled = !saveButton.isLoading && !deleteButton.isLoading),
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
            explicitBlockchain.value = contact.contact.chain != null
            selectedBlockchain.value = if (explicitBlockchain.value) contact.blockchain else zcashBlockchain
            contactAddress.value = contact.address
            contactName.value = contact.name
            originalContact.value = contact
        }
    }

    private fun canEditDraft() = originalContact.value != null && !isUpdatingContact.value && !isDeletingContact.value

    private fun onAddressChange(newValue: String) {
        val address = newValue.trim()
        if (!canEditDraft() || address == contactAddress.value) return
        val keepsExplicitZec = explicitBlockchain.value && selectedBlockchain.value == zcashBlockchain
        pendingClassification.value = address.takeUnless { pickedBlockchain || keepsExplicitZec }
        contactAddress.value = address
    }

    private fun applyAddressClassification(address: String, result: ContactAddressValidationResult?) {
        when (result) {
            ContactAddressValidationResult.Unavailable -> return
            ContactAddressValidationResult.Valid, ContactAddressValidationResult.NotUnique -> {
                explicitBlockchain.value = false
                selectedBlockchain.value = zcashBlockchain
            }
            else -> if (!explicitBlockchain.value) selectedBlockchain.value = null
        }
        pendingClassification.compareAndSet(address, null)
    }

    internal fun onBack() {
        if (!isUpdatingContact.value && !isDeletingContact.value) navigationRouter.back()
    }

    internal fun onUpdateButtonClick(origin: ContactSaveOrigin? = null) =
        viewModelScope.launch {
            val selectedBlockchain = selectedBlockchain.value ?: return@launch
            if (!canEditDraft() || origin?.permits() == false || pendingClassification.value != null) return@launch
            originalContact.value?.let { original ->
                isUpdatingContact.update { true }
                try {
                    val address = contactAddress.value
                    val chain = if (explicitBlockchain.value) {
                        original.contact.chain.takeIf {
                            it.equals(selectedBlockchain.chainTicker, ignoreCase = true)
                        } ?: selectedBlockchain.chainTicker
                    } else {
                        null
                    }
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

    internal fun canShowDeleteDialog() = deleteRequest?.let { it.origin?.permits() != false } == true

    internal fun onDeleteButtonClick(origin: ContactSaveOrigin? = null) {
        val contact = originalContact.value ?: return
        if (!canEditDraft() || origin?.permits() == false || canShowDeleteDialog()) return
        val request = DeleteRequest(contact, origin)
        deleteRequest = request
        _dialogState.value = ErrorState(
            title = stringRes(R.string.deleteWallet_sheet_title),
            message = stringRes(R.string.addressBook_alert_message),
            positive = ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_confirm),
                onClick = { onDeleteConfirmed(request) },
            ),
            negative = ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                onClick = { dismissDeleteRequest(request) },
            ),
            onBack = { dismissDeleteRequest(request) },
        )
    }

    private fun onDeleteConfirmed(request: DeleteRequest) =
        viewModelScope.launch {
            if (deleteRequest !== request) return@launch
            dismissDeleteRequest(request)
            if (!canEditDraft() || request.origin?.permits() == false || originalContact.value !== request.contact) {
                return@launch
            }
            isDeletingContact.value = true
            try {
                when (deleteContact(request.contact, request.origin)) {
                    ABContactSaveResult.ActionEnded -> Unit
                    ABContactSaveResult.StorageFailure ->
                        refusedGiftCardLink.storageError.value = stringRes(R.string.contact_error_deleteFailed)
                    else -> refusedGiftCardLink.storageError.value = null
                }
            } finally {
                isDeletingContact.value = false
            }
        }

    private fun dismissDeleteRequest(request: DeleteRequest) {
        if (deleteRequest !== request) return
        deleteRequest = null
        _dialogState.value = null
    }

    private class DeleteRequest(val contact: EnhancedABContact, val origin: ContactSaveOrigin?)

    private fun onBlockchainClick() =
        viewModelScope.launch {
            if (!canEditDraft()) return@launch
            val result = navigateToSelectSwapBlockchain()
            if (result != null && canEditDraft()) {
                pickedBlockchain = true
                explicitBlockchain.value = true
                selectedBlockchain.value = result
                pendingClassification.value = null
            }
        }
}
