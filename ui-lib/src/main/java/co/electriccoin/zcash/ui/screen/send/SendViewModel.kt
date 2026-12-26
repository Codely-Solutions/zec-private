package co.electriccoin.zcash.ui.screen.send

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.TransactionSizeBound
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.isPublicRecipient
import cash.z.ecc.android.sdk.type.AddressType
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.CreateProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateAddressUseCase
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import co.electriccoin.zcash.ui.screen.send.model.SendStage
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SendViewModel(
    exchangeRateRepository: ExchangeRateRepository,
    private val observeContactByAddress: ObserveContactByAddressUseCase,
    private val createProposal: CreateProposalUseCase,
    private val observeWalletAccounts: GetWalletAccountsUseCase,
    private val navigateToSelectRecipient: NavigateToSelectRecipientUseCase,
    private val validateAddress: ValidateAddressUseCase,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    internal data class AddressBookAction(
        val recipient: RecipientAddressState,
        val mode: SendAddressBookState.Mode,
        val isHintVisible: Boolean,
    )

    private companion object {
        const val RECIPIENT = "send_recipient"
        const val MAX_SAVED_RECIPIENT_CHARS = 4096
    }
    private var validation: Job? = null
    private var revision = Any()

    internal var formRevision by mutableStateOf(Any())
        private set

    private var validatingDraft: Job? = null
    private var includesAmount = false

    override fun onCleared() {
        validatingDraft?.cancel()
        super.onCleared()
    }

    internal fun onAmountOrMemoEdited() {
        if (includesAmount) validatingDraft?.cancel()
        formRevision = Any()
        onCreateZecSendClickJob?.cancel()
    }

    internal suspend fun acceptPrefill(draft: PrefillSendUseCase.Draft): AddressType? {
        validatingDraft = draft.job
        includesAmount = draft.data is PrefillSendData.All
        val address = when (val data = draft.data) {
            is PrefillSendData.All -> data.address.orEmpty()
            is PrefillSendData.FromAddressScan -> data.address
        }
        return acceptPrefill(address, draft::consume, wholeDraft = includesAmount)
    }

    internal suspend fun acceptPrefill(
        address: String,
        permits: () -> Boolean = { true },
        wholeDraft: Boolean = false,
    ): AddressType? {
        val form = formRevision
        val expected = revision
        val checked = validateAddress(address)
        currentCoroutineContext().ensureActive()
        val draftEdited = wholeDraft && form !== formRevision
        if (revision !== expected || draftEdited || !permits()) return null
        onRecipientAddressChanged(checked)
        return checked.paymentType
    }

    private val recipient = MutableStateFlow(RecipientAddressState.new("", null))
    val recipientAddressState = recipient.asStateFlow()

    private var onCreateZecSendClickJob: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val sendAddressBookState =
        recipientAddressState
            .flatMapLatest { recipientAddressState ->
                combine(
                    observeWalletAccounts.require(),
                    observeContactByAddress(recipientAddressState.address)
                ) { accounts, contact -> accounts to contact }
                    .flatMapLatest { (accounts, contact) ->
                        flow {
                            val exists =
                                contact != null ||
                                    accounts.any { it.unifiedAddress == recipientAddressState.address }
                            val isValid = recipientAddressState.type?.isNotValid == false
                            val mode =
                                if (isValid) {
                                    if (exists) {
                                        SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK
                                    } else {
                                        SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK
                                    }
                                } else {
                                    SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK
                                }
                            val isHintVisible = !exists && isValid

                            val action = AddressBookAction(recipientAddressState, mode, isHintVisible)
                            emit(action)
                            if (isHintVisible) {
                                delay(3.seconds)
                                emit(action.copy(isHintVisible = false))
                            }
                        }
                    }
            }.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                AddressBookAction(recipientAddressState.value, SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK, false)
            )

    init {
        savedStateHandle.get<String>(RECIPIENT)?.let(::editRecipient)
        exchangeRateRepository.refreshExchangeRateUsd()
    }

    internal fun bindAddressBook(action: AddressBookAction, capture: () -> PaymentReviewOrigin?) =
        SendAddressBookState(action.mode, action.isHintVisible) {
            capture()?.let { origin ->
                val current = {
                    origin.isCurrent() && recipientAddressState.value == action.recipient &&
                        sendAddressBookState.value.mode == action.mode
                }
                if (current()) {
                    val add = action.recipient.address.takeIf {
                        action.mode == SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK
                    }
                    navigateToSelectRecipient(origin.entryId, current, add)
                }
            }
        }

    internal fun initializeRecipient(sendArguments: Send) {
        if (savedStateHandle.contains(RECIPIENT)) return
        if (sendArguments.recipientAddress != null && sendArguments.recipientAddressType != null) {
            editRecipient(sendArguments.recipientAddress)
        }
    }

    internal fun editRecipient(address: String) {
        onRecipientAddressChanged(RecipientAddressState.new(address))
        if (address.isEmpty()) return
        validation = viewModelScope.launch {
            val checked = validateAddress(address)
            ensureActive()
            recipient.value = checked
        }
    }

    fun onRecipientAddressChanged(state: RecipientAddressState) {
        validatingDraft?.cancel()
        validatingDraft = null
        revision = Any()
        formRevision = Any()
        // Bound the saved draft, never truncate a destination or revive an older route address.
        savedStateHandle[RECIPIENT] = state.address.takeIf { it.length <= MAX_SAVED_RECIPIENT_CHARS }.orEmpty()
        onCreateZecSendClickJob?.cancel()
        validation?.cancel()
        recipient.value = state
    }

    internal fun onCreateZecSendClick(
        newZecSend: ZecSend,
        amountState: AmountState,
        renderedRecipient: RecipientAddressState,
        origin: PaymentReviewOrigin,
        renderedForm: Any,
        setSendStage: (SendStage) -> Unit
    ) {
        if (newZecSend.destination.address != renderedRecipient.address) return
        startReview(renderedRecipient, origin, renderedForm, setSendStage) { request ->
            invoke(newZecSend, amountState.lastFieldChangedByUser == AmountField.FIAT, request)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun startReview(
        renderedRecipient: RecipientAddressState,
        origin: PaymentReviewOrigin,
        renderedForm: Any,
        setSendStage: (SendStage) -> Unit,
        prepare: suspend CreateProposalUseCase.(PaymentReviewOrigin) -> Unit,
    ) {
        val request = PaymentReviewOrigin(origin.entryId, origin.account) {
            renderedForm === formRevision && origin.isCurrent()
        }
        if (onCreateZecSendClickJob?.isActive == true || !request.isCurrent()) return
        if (renderedRecipient.type !is AddressType.Valid || renderedRecipient != recipientAddressState.value) return
        onCreateZecSendClickJob =
            viewModelScope.launch {
                try {
                    createProposal.prepare(request)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    if (request.isCurrent()) setSendStage(SendStage.SendFailure)
                }
            }
    }
}

internal fun SendViewModel.reviewShieldedMax(
    recipient: RecipientAddressState,
    memo: MemoState,
    origin: PaymentReviewOrigin,
    renderedForm: Any,
    bound: () -> TransactionSizeBound,
    setSendStage: (SendStage) -> Unit,
) {
    if (origin.account !is ZodlAccount || memo !is MemoState.Correct) return
    val text = if (recipient.paymentType.isPublicRecipient) "" else memo.text
    startReview(recipient, origin, renderedForm, setSendStage) { request ->
        open(PaymentDraft.ShieldedMax(recipient.address, text, bound()), request)
    }
}
