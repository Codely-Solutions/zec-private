package co.electriccoin.zcash.ui.screen.swap.ab

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.usecase.ContactAddressValidationResult
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateContactNameResult
import co.electriccoin.zcash.ui.common.usecase.ValidateGenericABContactNameUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSwapABContactAddressUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.PickerState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.contact.ABContactState
import co.electriccoin.zcash.ui.screen.contact.RefusedGiftCardLinkAddress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AddSwapABContactVM(
    private val args: AddSwapABContactArgs,
    private val validateABSwapContactAddress: ValidateSwapABContactAddressUseCase,
    private val validateGenericABContactName: ValidateGenericABContactNameUseCase,
    private val saveABContact: SaveABContactUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToSelectSwapBlockchain: NavigateToSelectSwapBlockchainUseCase,
    simpleSwapAssetProvider: SimpleSwapAssetProvider,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val contactAddress = MutableStateFlow(args.address.orEmpty())
    private val contactName = MutableStateFlow("")
    private val selectedBlockchain =
        MutableStateFlow<SwapBlockchain?>(
            simpleSwapAssetProvider.getCuratedSwapAssets().firstOrNull {
                args.network != null && args.network.equals(it.chainTicker, ignoreCase = true)
            }?.blockchain
        )
    private val isSavingContact = MutableStateFlow(false)

    private val refusedGiftCardLink = RefusedGiftCardLinkAddress()

    private val blockChainPickerState =
        combine(selectedBlockchain, isSavingContact) { blockchain, isSaving ->
            PickerState(
                bigIcon = blockchain?.chainIcon,
                smallIcon = null,
                text = blockchain?.chainName,
                placeholder = stringRes(co.electriccoin.zcash.ui.design.R.string.general_select),
                isEnabled = args.network == null && !isSaving,
                onClick = ::onBlockchainClick
            )
        }

    private val contactAddressError =
        combine(contactAddress, selectedBlockchain) { address, blockchain ->
            if (address.isEmpty() ||
                (blockchain == null && !GiftCardSecretDetector.mayContainGiftCardSecret(address))
            ) {
                null
            } else {
                when (validateABSwapContactAddress(address, blockchain)) {
                    ContactAddressValidationResult.Invalid -> {
                        stringRes(R.string.send_error_invalidAddress)
                    }

                    ContactAddressValidationResult.NotUnique -> {
                        stringRes(R.string.contact_chain_address_error_not_unique)
                    }

                    ContactAddressValidationResult.GiftCardLink -> {
                        stringRes(R.string.contact_error_giftCardLink)
                    }

                    ContactAddressValidationResult.Valid -> {
                        null
                    }
                }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private val contactAddressState =
        refusedGiftCardLink.withAddressError(contactAddress, contactAddressError) { address, contactAddressError ->
            TextFieldState(
                value = stringRes(address),
                error = contactAddressError,
                onValueChange = ::onAddressChange
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val contactNameError =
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
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private val contactNameState =
        combine(contactName, contactNameError) { name, contactNameError ->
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
            contactAddressState,
            contactNameState,
            isSavingContact,
            selectedBlockchain
        ) { address, name, isSavingContact, blockchain ->
            ButtonState(
                text = stringRes(R.string.general_save),
                isEnabled =
                    blockchain != null &&
                        address.error == null &&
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
            contactAddressState,
            contactNameState,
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
            val result = navigateToSelectSwapBlockchain()
            if (result != null &&
                (args.network == null || args.network.equals(result.chainTicker, ignoreCase = true))
            ) {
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
            if (args.network != null &&
                !args.network.equals(blockchain.chainTicker, ignoreCase = true)
            ) {
                return@launch
            }
            isSavingContact.update { true }
            try {
                val address = contactAddress.value
                val result =
                    saveABContact(
                        name = contactName.value,
                        address = address,
                        chain = blockchain.chainTicker,
                        sourceEntryId = sourceEntryId,
                        displayedPermit = displayedPermit,
                    )
                refusedGiftCardLink.onSaveResult(address, result)
            } finally {
                isSavingContact.update { false }
            }
        }
}
