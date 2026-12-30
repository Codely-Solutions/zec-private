package co.electriccoin.zcash.ui.screen.send

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.TransactionSizeBound
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.CreateProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import co.electriccoin.zcash.ui.common.usecase.asPaymentLink
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import co.electriccoin.zcash.ui.screen.send.model.SendStage
import co.electriccoin.zcash.ui.screen.send.model.maxMemo
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.job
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
        cancelReview()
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

    private var preparingMax = false
    private var preparation by mutableStateOf<Job?>(null)
    internal val preparingReview get() = preparation != null

    internal fun onBalancesHidden() {
        if (preparingReview && preparingMax) {
            formRevision = Any()
            cancelReview()
        }
    }

    internal fun cancelReview() {
        val previous = preparation
        preparation = null
        previous?.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val sendAddressBookState =
        recipientAddressState
            .flatMapLatest { recipientAddressState ->
                if (recipientAddressState.isLink) {
                    return@flatMapLatest flow {
                        val mode = SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK
                        emit(AddressBookAction(recipientAddressState, mode, false))
                    }
                }
                combine(
                    observeWalletAccounts.complete(),
                    observeContactByAddress(recipientAddressState.address)
                ) { accounts, contact -> accounts to contact }
                    .flatMapLatest { (accounts, contact) ->
                        flow {
                            val exists =
                                contact?.match != null ||
                                    accounts?.any { it.unifiedAddress == recipientAddressState.address } != false
                            val isValid = recipientAddressState.type?.isNotValid == false
                            val mode =
                                if (isValid && contact != null) {
                                    if (exists) {
                                        SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK
                                    } else {
                                        SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK
                                    }
                                } else {
                                    SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK
                                }
                            val isHintVisible = contact != null && !exists && isValid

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
        val input = RecipientAddressState.new(address)
        onRecipientAddressChanged(input)
        if (address.isEmpty() || input.isLink) return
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
        // A payment URI may include a private memo. Keep it out of Android saved state.
        savedStateHandle[RECIPIENT] = state.address.takeIf {
            it.length <= MAX_SAVED_RECIPIENT_CHARS && ':' !in it && '?' !in it
        }.orEmpty()
        cancelReview()
        validation?.cancel()
        recipient.value = state
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun launchReview(
        renderedRecipient: RecipientAddressState,
        origin: PaymentReviewOrigin,
        renderedForm: Any,
        setSendStage: (SendStage) -> Unit,
        max: Boolean = false,
        prepare: suspend CreateProposalUseCase.(PaymentReviewOrigin) -> Unit,
    ) {
        val request = PaymentReviewOrigin(origin.entryId, origin.account) {
            renderedForm === formRevision && origin.isCurrent()
        }
        if (preparingReview || !request.isCurrent()) return
        if (renderedRecipient != recipientAddressState.value) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val attempt = coroutineContext.job
            try {
                ensureActive()
                preparingMax = max
                preparation = attempt
                createProposal.prepare(request)
            } catch (_: Exception) {
                ensureActive()
                if (request.isCurrent()) setSendStage(SendStage.SendFailure)
            } finally {
                if (preparation === attempt) preparation = null
            }
        }
    }
}

internal fun SendViewModel.onCreateZecSendClick(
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

internal fun SendViewModel.updateRecipient(rendered: RecipientAddressState, input: String) {
    if (rendered.checkUnavailable && input == rendered.address && rendered != recipientAddressState.value) return
    editRecipient(input)
}

internal fun SendViewModel.reviewLink(
    renderedRecipient: RecipientAddressState,
    origin: PaymentReviewOrigin,
    renderedForm: Any,
    setSendStage: (SendStage) -> Unit,
    parse: Zip321ParseUriValidationUseCase,
    setMemo: (MemoState) -> Unit,
    onInvalid: () -> Unit,
) {
    if (!renderedRecipient.isLink) return
    launchReview(renderedRecipient, origin, renderedForm, setSendStage) { request ->
        val uri = renderedRecipient.address.asPaymentLink()
        val payment = uri?.let { parse(it) }
        currentCoroutineContext().ensureActive()
        if (!request.isCurrent()) return@launchReview
        when {
            payment is Zip321ParseUriValidation.Valid && payment.isSingle -> {
                if (payment.amount == null) {
                    val draft = payment.editableDraft()
                    editRecipient(checkNotNull(draft.address))
                    setMemo(MemoState.new(draft.memos?.singleOrNull().orEmpty(), draft.address))
                } else {
                    open(PaymentDraft.Zip321(payment.zip321Uri), request)
                }
            }
            payment is Zip321ParseUriValidation.SingleAddress && uri == "zcash:" + payment.address ->
                editRecipient(payment.address)
            else -> onInvalid()
        }
    }
}

private fun SendViewModel.startReview(
    renderedRecipient: RecipientAddressState,
    origin: PaymentReviewOrigin,
    renderedForm: Any,
    setSendStage: (SendStage) -> Unit,
    prepare: suspend CreateProposalUseCase.(PaymentReviewOrigin) -> Unit,
) {
    if (renderedRecipient.type !is AddressType.Valid) return
    launchReview(renderedRecipient, origin, renderedForm, setSendStage, prepare = prepare)
}

internal fun SendViewModel.reviewShieldedMax(
    recipient: RecipientAddressState,
    memo: MemoState,
    origin: PaymentReviewOrigin,
    renderedForm: Any,
    bound: () -> TransactionSizeBound,
    setSendStage: (SendStage) -> Unit,
) {
    if (origin.account !is ZodlAccount || recipient.type !is AddressType.Valid) return
    val text = recipient.maxMemo(memo) ?: return
    launchReview(recipient, origin, renderedForm, setSendStage, max = true) { request ->
        open(PaymentDraft.ShieldedMax(recipient.address, text, bound()), request)
    }
}
