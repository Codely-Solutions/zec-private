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
import co.electriccoin.zcash.ui.common.usecase.ContactAddressValidationResult
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateContactNameResult
import co.electriccoin.zcash.ui.common.usecase.ValidateGenericABContactNameUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSwapABContactAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateZashiABContactAddressUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.PickerState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AddGenericABContactVM(
    args: AddGenericABContactArgs,
    blockchainProvider: BlockchainProvider,
    private val validateZashiABContactAddress: ValidateZashiABContactAddressUseCase,
    private val validateSwapABContactAddress: ValidateSwapABContactAddressUseCase,
    private val validateGenericABContactName: ValidateGenericABContactNameUseCase,
    private val saveABContact: SaveABContactUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToSelectSwapBlockchain: NavigateToSelectSwapBlockchainUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val zcashBlockchain = blockchainProvider.getZcashBlockchain()

    private val contactAddress = MutableStateFlow(args.address.orEmpty())
    private val contactName = MutableStateFlow("")
    private val selectedBlockchain = MutableStateFlow<SwapBlockchain?>(null)
    private val isSavingContact = MutableStateFlow(false)

    private val refusedGiftCardLink = RefusedGiftCardLinkAddress()

    private val addressZashiValidation =
        validateZashiABContactAddress.observe(contactAddress)
            .map { (address, result) ->
                if (contactAddress.value == address) {
                    if (result == ContactAddressValidationResult.Valid ||
                        result == ContactAddressValidationResult.NotUnique
                    ) {
                        selectedBlockchain.update { zcashBlockchain }
                    } else if (selectedBlockchain.value == zcashBlockchain &&
                        result != ContactAddressValidationResult.Unavailable
                    ) {
                        selectedBlockchain.update { null }
                    }
                }
                result.takeIf { contactAddress.value == address }
            }

    private val addressSwapValidation =
        validateSwapABContactAddress.observe(contactAddress, selectedBlockchain)

    private val addressValidation =
        combine(
            addressZashiValidation,
            addressSwapValidation,
            selectedBlockchain
        ) {
            zashiValidation,
            swapValidation,
            blockchain
            ->
            val validation =
                when {
                    swapValidation == ContactAddressValidationResult.GiftCardLink -> swapValidation
                    blockchain == null -> zashiValidation.takeIf {
                        it == ContactAddressValidationResult.Unavailable
                    }
                    blockchain == zcashBlockchain -> zashiValidation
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

    private val blockChainPickerState =
        combine(selectedBlockchain, isSavingContact) { blockchain, isSaving ->
            PickerState(
                bigIcon = blockchain?.chainIcon,
                smallIcon = null,
                text = blockchain?.chainName,
                placeholder = stringRes(co.electriccoin.zcash.ui.design.R.string.general_select),
                isEnabled = !isSaving && blockchain != zcashBlockchain,
                onClick = ::onBlockchainClick
            )
        }

    private val addressState =
        refusedGiftCardLink.withAddressError(contactAddress, addressValidation) { address, contactAddressError ->
            TextFieldState(
                value = stringRes(address),
                error = contactAddressError,
                onValueChange = ::onAddressChange
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val nameError =
        contactName
            .mapLatest { name ->
                if (name.isEmpty()) {
                    null
                } else {
                    when (validateGenericABContactName(name)) {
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

    private val saveButtonState =
        combine(
            addressState,
            nameState,
            isSavingContact,
            selectedBlockchain,
        ) { address, name, isSavingContact, blockchain ->
            ButtonState(
                text = stringRes(R.string.general_save),
                isEnabled =
                    blockchain != null && address.error == null &&
                        name.error == null &&
                        contactAddress.value.isNotEmpty() &&
                        contactName.value.isNotBlank(),
                onClick = { onSaveButtonClick() },
                isLoading = isSavingContact,
                hapticFeedbackType = HapticFeedbackType.Confirm
            )
        }

    val state =
        combine(
            addressState,
            nameState,
            saveButtonState,
            blockChainPickerState,
            refusedGiftCardLink.storageError,
        ) { address, name, saveButton, picker, storageError ->
            ABContactState(
                info = null,
                title = stringRes(R.string.addressBook_addNewContact),
                walletAddress = address,
                contactName = name,
                chain = picker,
                negativeButton = null,
                positiveButton = saveButton,
                operationError = storageError,
                onBack = ::onBack
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private fun onBlockchainClick() =
        viewModelScope.launch {
            if (isSavingContact.value) return@launch
            val result = navigateToSelectSwapBlockchain(sourceEntryId)
            if (result != null) {
                selectedBlockchain.update { result }
            }
        }

    private fun onBack() {
        if (!isSavingContact.value) navigationRouter.backFrom(sourceEntryId)
    }

    private fun onAddressChange(newValue: String) = contactAddress.update { newValue.trim() }

    internal fun onSaveButtonClick(displayedPermit: () -> Boolean = { true }) =
        viewModelScope.launch {
            if (isSavingContact.value || !displayedPermit()) return@launch
            val blockchain = selectedBlockchain.value ?: return@launch
            isSavingContact.update { true }
            try {
                val address = contactAddress.value
                val result =
                    saveABContact(
                        name = contactName.value,
                        address = address,
                        chain = blockchain.takeIf { it != zcashBlockchain }?.chainTicker,
                        sourceEntryId = sourceEntryId,
                        displayedPermit = displayedPermit,
                    )
                refusedGiftCardLink.onSaveResult(address, result)
            } finally {
                isSavingContact.update { false }
            }
        }
}
