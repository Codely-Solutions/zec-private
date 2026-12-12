package co.electriccoin.zcash.ui.screen.contact

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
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
import co.electriccoin.zcash.ui.design.util.StringResource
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
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val zcashBlockchain = blockchainProvider.getZcashBlockchain()

    private val originalContact = MutableStateFlow<EnhancedABContact?>(null)
    private val contactAddress = MutableStateFlow("")
    private val contactName = MutableStateFlow("")
    private val selectedBlockchain = MutableStateFlow<SwapBlockchain?>(null)
    private val pendingAddressClassification = MutableStateFlow<PendingAddressClassification?>(null)

    private val isUpdatingContact = MutableStateFlow(false)
    private val isDeletingContact = MutableStateFlow(false)

    private val refusedGiftCardLink = RefusedGiftCardLinkAddress()
    private val completionTitle = MutableStateFlow<StringResource?>(null)
    private val operationState = combine(refusedGiftCardLink.storageError, completionTitle, ::Pair)

    private val _dialogState = MutableStateFlow<ErrorState?>(null)
    val dialogState = _dialogState.asStateFlow()

    private val blockChainPickerState =
        combine(selectedBlockchain, originalContact, isUpdatingContact, isDeletingContact) {
            blockchain, contact, isUpdating, isDeleting ->
            val canChangeChain = blockchain != zcashBlockchain || contact.keepsExplicitZec(blockchain, zcashBlockchain)
            PickerState(
                bigIcon = blockchain?.chainIcon,
                smallIcon = null,
                text = blockchain?.chainName,
                isEnabled = !isUpdating && !isDeleting && canChangeChain,
                placeholder = stringRes(co.electriccoin.zcash.ui.design.R.string.general_select),
                onClick = ::onBlockchainClick
            )
        }

    private val addressZashiValidation =
        validateZashiABContactAddress.observe(contactAddress, originalContact, requireOriginal = true)
            .map { (address, result) ->
                applyAddressClassification(address, result)
                result
            }

    private val addressSwapValidation =
        validateSwapABContactAddress.observe(
            contactAddress, selectedBlockchain, originalContact, requireOriginal = true,
        )

    private val addressValidation =
        combine(
            addressZashiValidation,
            addressSwapValidation,
            selectedBlockchain,
            originalContact,
            pendingAddressClassification,
        ) {
            zashiValidation,
            swapValidation,
            blockchain,
            contact,
            pending,
            ->
            val keepsStoredChain = contact?.contact?.chain.equals(blockchain?.chainTicker, ignoreCase = true)
            val validation =
                when {
                    swapValidation == ContactAddressValidationResult.GiftCardLink -> swapValidation
                    pending != null && zashiValidation == ContactAddressValidationResult.Unavailable -> zashiValidation
                    blockchain == null -> zashiValidation
                    blockchain == zcashBlockchain && !keepsStoredChain -> zashiValidation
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
                    if (canEditDraft()) contactName.update { newValue }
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
            pendingAddressClassification,
        ) {
            address,
            name,
            isUpdatingContact,
            contact,
            blockchain,
            classification,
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
                    classification == null && contact != null && blockchain != null &&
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
        combine(isDeletingContact, originalContact) { isDeletingContact, contact ->
            ButtonState(
                text = stringRes(R.string.general_delete),
                isEnabled = contact != null,
                onClick = { onDeleteButtonClick() },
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
            operationState,
            blockChainPickerState,
        ) { address, name, saveButton, deleteButton, (storageError, completed), blockchainPicker ->
            val canEdit = completed == null && !saveButton.isLoading && !deleteButton.isLoading
            ABContactState(
                info = null,
                title = completed ?: stringRes(R.string.update_contact_title),
                walletAddress = address.copy(isEnabled = canEdit, error = address.error.takeIf { completed == null }),
                contactName = name.copy(isEnabled = canEdit, error = name.error.takeIf { completed == null }),
                chain = blockchainPicker.copy(isEnabled = canEdit && blockchainPicker.isEnabled),
                negativeButton = deleteButton.takeIf { completed == null },
                positiveButton = if (completed == null) saveButton else ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
                    onClick = ::onBack,
                ),
                operationError = storageError.takeIf { completed == null },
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
                is UpdateGenericABContactArgs -> null // An older route has no exact stored-record identity.
                is UpdateABContactByIdentityArgs -> getContactByAddress(args.identity)
            }
            if (contact == null) {
                _dialogState.value = ErrorState(
                    title = stringRes(R.string.contact_error_unavailable_title),
                    message = stringRes(R.string.contact_error_unavailable_message),
                    positive = ButtonState(
                        text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
                        onClick = ::onBack,
                    ),
                    negative = null,
                    onBack = ::onBack,
                )
                return@launch
            }
            contactAddress.value = contact.address
            contactName.value = contact.name
            originalContact.value = contact
            selectedBlockchain.value = if (contact.contact.chain == null) zcashBlockchain else contact.blockchain
        }
    }

    private fun canEditDraft() = originalContact.value != null && !isUpdatingContact.value && !isDeletingContact.value

    private fun onAddressChange(newValue: String) {
        val address = newValue.trim()
        if (!canEditDraft() || address == contactAddress.value) return
        val contact = originalContact.value ?: return
        pendingAddressClassification.value = PendingAddressClassification(address, contact)
            .takeUnless { contact.keepsExplicitZec(selectedBlockchain.value, zcashBlockchain) }
        contactAddress.value = address
    }

    private fun applyAddressClassification(address: String, result: ContactAddressValidationResult?) {
        if (result == ContactAddressValidationResult.Unavailable) return
        val pending = pendingAddressClassification.value?.takeIf {
            it.address == address && originalContact.value === it.contact
        } ?: return
        when (result) {
            ContactAddressValidationResult.Valid,
            ContactAddressValidationResult.NotUnique -> selectedBlockchain.value = zcashBlockchain
            else -> if (selectedBlockchain.value == zcashBlockchain) selectedBlockchain.value = null
        }
        pendingAddressClassification.compareAndSet(pending, null)
    }

    private data class PendingAddressClassification(val address: String, val contact: EnhancedABContact)

    private fun onBack() {
        if (!isUpdatingContact.value && !isDeletingContact.value) navigationRouter.backFrom(sourceEntryId)
    }

    internal fun onUpdateButtonClick(displayedPermit: () -> Boolean = { true }) =
        viewModelScope.launch {
            if (!displayedPermit()) return@launch
            val selectedBlockchain = selectedBlockchain.value
            if (!canEditDraft() || selectedBlockchain == null || pendingAddressClassification.value != null) {
                return@launch
            }
            originalContact.value?.let { original ->
                isUpdatingContact.update { true }
                try {
                    val address = contactAddress.value
                    val chain = if (original.contact.chain.equals(selectedBlockchain.chainTicker, ignoreCase = true)) {
                        original.contact.chain
                    } else {
                        selectedBlockchain.takeIf { it != zcashBlockchain }?.chainTicker
                    }
                    val result =
                        updateContact(
                            contact = original,
                            name = contactName.value,
                            address = address,
                            chain = chain,
                            sourceEntryId = sourceEntryId,
                            displayedPermit = displayedPermit,
                        )
                    refusedGiftCardLink.onSaveResult(address, result)
                    if (result == ABContactSaveResult.Saved) finishMutation(stringRes(R.string.contact_saved))
                } finally {
                    isUpdatingContact.update { false }
                }
            }
        }

    internal fun onDeleteButtonClick(displayedPermit: () -> Boolean = { true }) {
        val contact = originalContact.value ?: return
        if (!displayedPermit() || isUpdatingContact.value || isDeletingContact.value) return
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
                            onClick = { onDeleteConfirmed(contact, displayedPermit) }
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

    private fun onDeleteConfirmed(contact: EnhancedABContact, displayedPermit: () -> Boolean) =
        viewModelScope.launch {
            _dialogState.value = null
            if (!displayedPermit() || originalContact.value !== contact) return@launch
            if (isDeletingContact.value || isUpdatingContact.value) return@launch
            isDeletingContact.update { true }
            try {
                val result = deleteContact(contact, sourceEntryId, displayedPermit)
                if (result == ABContactSaveResult.Saved) finishMutation(stringRes(R.string.contact_deleted))
                refusedGiftCardLink.storageError.value =
                    if (result == ABContactSaveResult.StorageFailure) {
                        stringRes(R.string.contact_error_deleteFailed)
                    } else {
                        null
                    }
            } finally {
                isDeletingContact.update { false }
            }
        }

    private fun onDeleteCancelled() {
        _dialogState.value = null
    }

    private fun finishMutation(title: StringResource) {
        originalContact.value = null
        _dialogState.value = null
        completionTitle.value = title
    }

    private fun onBlockchainClick() =
        viewModelScope.launch {
            if (!canEditDraft()) return@launch
            val result = navigateToSelectSwapBlockchain(sourceEntryId)
            if (result != null && canEditDraft()) {
                pendingAddressClassification.value = null
                selectedBlockchain.update { result }
            }
        }
}

private fun EnhancedABContact?.keepsExplicitZec(
    selectedBlockchain: SwapBlockchain?,
    zcashBlockchain: SwapBlockchain,
): Boolean =
    this?.contact?.chain.equals(zcashBlockchain.chainTicker, ignoreCase = true) &&
        selectedBlockchain?.chainTicker.equals(zcashBlockchain.chainTicker, ignoreCase = true)
