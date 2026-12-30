package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.common.usecase.ReviewedPayment
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.usecase.ContactLookup
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.hasTransparentPayment
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ChipButtonState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ReviewTransactionVM(
    getWalletAccounts: GetWalletAccountsUseCase,
    observeContactByAddress: ObserveContactByAddressUseCase,
    observeProposal: ObserveProposalUseCase,
    observeAccountIcon: ObserveAccountIconUseCase,
    private val rates: ExchangeRateRepository,
    private val navigationRouter: NavigationRouter,
    private val submitProposal: SubmitProposalUseCase,
    private val reviews: ReviewedPaymentStore,
    private val preparation: PreparePaymentReviewUseCase,
    private val args: ReviewTransactionArgs,
    private val entryId: String,
) : ViewModel() {
    internal val publicInputs = PublicInputWarning()
    private val visit = MutableStateFlow<ScreenVisit?>(null)

    internal fun onVisit(current: ScreenVisit?) {
        visit.value = current
    }

    private val reviewed = combine(reviews.active, observeProposal.observeNullable()) { expected, published ->
        expected?.takeIf { it.id == args.reviewId && it.proposal === published && reviews.permits(it) }
    }

    private val isReceiverExpanded = MutableStateFlow(false)

    private val orchardAcknowledged = MutableStateFlow(false)

    private val exchangeRate = rates.state.map { state ->
        if (state is ExchangeRateState.Data && state.usableConversion() == null) {
            state.copy(currencyConversion = null)
        } else {
            state
        }
    }

    @Suppress("DestructuringDeclarationWithTooManyEntries")
    @OptIn(ExperimentalCoroutinesApi::class)
    private val baseState = reviewed.flatMapLatest { expected ->
        if (expected == null) return@flatMapLatest flowOf(null)
        val account = expected.owner.account
        val proposal = expected.proposal
        combine(
            observeAccountIcon.observeAll(),
            observeContactByAddress(proposal.destination.address),
            combine(isReceiverExpanded, visit) { expanded, current -> expanded to current },
            exchangeRate,
            getWalletAccounts.membership(),
        ) { colors, contact, receiver, rate, membership ->
            val icon = observeAccountIcon.iconOf(colors, account)
            when (proposal) {
                is Zip321TransactionProposal -> createZip321State(
                    expected, contact, icon, receiver.first, rate, receiver.second
                )
                else -> createState(account, icon, proposal, contact?.match, rate, membership?.ids?.size != 1)
            } to expected
        }
    }

    val state =
        combine(baseState, orchardAcknowledged, visit) { base, acknowledged, displayedVisit ->
            if (base == null) {
                unavailableReview { onBack(displayedVisit, null) }
            } else {
                val (state, expected) = base
                val needsWarning = !acknowledged && expected.proposal.proposal.usesOrchardInputs()
                state.copy(
                    primaryButton = state.primaryButton.copy(
                        onClick = { if (!needsWarning) onConfirmClick(expected, displayedVisit) },
                    ),
                    onBack = { onBack(displayedVisit, expected) },
                    orchardWarningSheet = warningForVisit(needsWarning, displayedVisit, expected),
                )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private var onConfirmClickJob: Job? = null

    // The review ID is fixed for this screen. A warning and the blocked Send action must
    // come from the same state, including on the first frame and after resubscription.
    private fun warningForVisit(
        needed: Boolean,
        displayedVisit: ScreenVisit?,
        expected: ReviewedPayment,
    ): ZashiConfirmationState? {
        if (!needed || displayedVisit == null) return null
        val active = {
            visit.value === displayedVisit && displayedVisit.isCurrent() &&
                !orchardAcknowledged.value && reviews.permits(expected)
        }
        return orchardWarningSheetState(
            usesOrchardInputs = true,
            onContinue = { if (active()) orchardAcknowledged.value = true },
            onCancel = { if (active()) onBack(displayedVisit, expected) },
        )
    }

    private fun createState(
        selectedWallet: WalletAccount,
        selectedWalletIcon: ImageResource,
        transactionProposal: SendTransactionProposal,
        addressBookContact: EnhancedABContact?,
        exchangeRateState: ExchangeRateState,
        showSender: Boolean
    ) = ReviewTransactionState(
        title =
            when (selectedWallet) {
                is KeystoneAccount -> stringRes(R.string.send_review)
                is LedgerAccount -> stringRes(R.string.send_review)
                is ViewOnlyAccount -> stringRes(R.string.send_review)
                is ZodlAccount -> if (transactionProposal is RegularTransactionProposal &&
                    transactionProposal.isShieldedMax
                ) {
                    stringRes(R.string.private_max_title)
                } else {
                    stringRes(R.string.send_confirmationTitle)
                }
            },
        items =
            listOfNotNull(
                AmountState(
                    title = stringRes(R.string.private_total_zec_to_spend),
                    amount = transactionProposal.amount + transactionProposal.proposal.totalFeeRequired(),
                    exchangeRate = exchangeRateState,
                ),
                ReceiverState(
                    title = stringRes(R.string.send_to),
                    name = addressBookContact?.name?.let { stringRes(it) },
                    address = stringResByAddress(transactionProposal.destination.address, Ellipsize.NONE)
                ),
                SenderState(
                    title = stringRes(R.string.accounts_sendingFrom),
                    icon = selectedWalletIcon,
                    name = selectedWallet.name
                ).takeIf { showSender },
                FinancialInfoState(
                    title = stringRes(R.string.send_amount),
                    amount = transactionProposal.amount
                ),
                FinancialInfoState(
                    title = stringRes(R.string.private_wallet_transaction_fee),
                    amount = transactionProposal.proposal.totalFeeRequired()
                ),
                transactionProposal.memo
                    .takeIf { it.value.isNotEmpty() }
                    ?.let {
                        MessageState(
                            title = stringRes(R.string.send_message),
                            message = stringRes(it.value)
                        )
                    }?.takeIf { transactionProposal.destination !is WalletAddress.Transparent },
                transactionProposal.publicPaymentNotice(),
                orchardPrivacyWarningState(transactionProposal.proposal.usesOrchardInputs()),
            ),
        primaryButton =
            ButtonState(
                text =
                    when (selectedWallet) {
                        is KeystoneAccount -> stringRes(R.string.keystone_confirm)
                        is LedgerAccount -> stringRes(R.string.ledger_confirm)
                        is ViewOnlyAccount -> stringRes(R.string.tabs_send)
                        is ZodlAccount -> stringRes(R.string.tabs_send)
                    },
                style = orchardPrivacyWarningButtonStyle(transactionProposal.proposal.usesOrchardInputs()),
                onClick = {}
            ),
        onBack = {},
    )

    private fun createZip321State(
        expected: ReviewedPayment,
        lookup: ContactLookup?,
        selectedWalletIcon: ImageResource,
        isReceiverExpanded: Boolean,
        exchangeRateState: ExchangeRateState,
        displayedVisit: ScreenVisit?,
    ) = ReviewTransactionState(
        title = stringRes(R.string.send_requestPayment_title),
        items =
            listOfNotNull(
                AmountState(
                    title = null,
                    amount = expected.proposal.amount,
                    exchangeRate = exchangeRateState,
                ),
                SenderState(
                    title = stringRes(R.string.accounts_sendingFrom),
                    icon = selectedWalletIcon,
                    name = expected.owner.account.name
                ),
                ReceiverExpandedState(
                    title = stringRes(R.string.send_requestPayment_requestedBy),
                    name = lookup?.match?.name?.let { stringRes(it) },
                    address =
                        stringResByAddress(
                            expected.proposal.destination.address,
                            if (isReceiverExpanded) Ellipsize.NONE else Ellipsize.END
                        ),
                    showButton =
                        ChipButtonState(
                            startIcon =
                                if (isReceiverExpanded) {
                                    co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_up
                                } else {
                                    co.electriccoin.zcash.ui.design.R.drawable.ic_chevron_down
                                },
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_show),
                            onClick = ::onExpandReceiverClick
                        ),
                    saveButton =
                        ChipButtonState(
                            startIcon = R.drawable.ic_user_plus,
                            text = stringRes(R.string.general_save),
                            onClick = { onAddContactClick(expected, displayedVisit) }
                        ).takeIf { lookup != null && lookup.match == null }
                ),
                expected.proposal.memo.takeIf { it.value.isNotEmpty() }?.let {
                    MessageState(
                        title = stringRes(R.string.send_requestPayment_for),
                        message = stringRes(it.value)
                    )
                },
                FinancialInfoState(
                    title = stringRes(R.string.private_wallet_transaction_fee),
                    amount = expected.proposal.proposal.totalFeeRequired()
                ),
                expected.proposal.publicPaymentNotice(),
                orchardPrivacyWarningState(expected.proposal.proposal.usesOrchardInputs()),
            ),
        primaryButton =
            ButtonState(
                style = orchardPrivacyWarningButtonStyle(expected.proposal.proposal.usesOrchardInputs()),
                text =
                    when (expected.owner.account) {
                        is KeystoneAccount -> stringRes(R.string.keystone_confirm)
                        is LedgerAccount -> stringRes(R.string.ledger_confirm)
                        is ViewOnlyAccount -> stringRes(R.string.tabs_send)
                        is ZodlAccount -> stringRes(R.string.tabs_send)
                    },
                onClick = {}
            ),
        onBack = {},
    )

    private fun onExpandReceiverClick() = isReceiverExpanded.update { !it }

    private fun onBack(displayedVisit: ScreenVisit?, expected: ReviewedPayment?) {
        if (displayedVisit?.isCurrent() != true || onConfirmClickJob?.isActive == true) return
        navigationRouter.navigateFromVisit(entryId, displayedVisit::isCurrent) {
            val original = reviews.current.value?.takeIf { it.id == args.reviewId }
            if (original != null && (original === expected || original.owner.account is ZodlAccount)) {
                preparation.discard(original)
            }
            NavigationCommand.Back
        }
    }

    private fun onConfirmClick(expected: ReviewedPayment, displayedVisit: ScreenVisit?) {
        if (displayedVisit?.isCurrent() != true || onConfirmClickJob?.isActive == true) return
        onConfirmClickJob = viewModelScope.launch {
            submitProposal.submitReviewed(expected, entryId, displayedVisit) { total ->
                publicInputs.confirm(displayedVisit, total, reviewed.map { it === expected })
            }
        }
    }

    private fun canSaveContact() = onConfirmClickJob?.isActive != true &&
        state.value?.items?.any { it is ReceiverExpandedState && it.saveButton != null } == true

    private fun onAddContactClick(expected: ReviewedPayment, displayedVisit: ScreenVisit?) {
        val current = {
            displayedVisit?.isCurrent() == true && visit.value === displayedVisit &&
                reviews.permits(expected) && canSaveContact()
        }
        if (current()) {
            navigationRouter.navigateFromVisit(entryId, current) {
                NavigationCommand.Forward(listOf(AddZashiABContactArgs(expected.proposal.destination.address)))
            }
        }
    }
}

// Spec §8 "Orchard Privacy Warning on Regular Send": extracted as pure functions so they're
// directly testable without mocking the whole VM (mirrors GetHomeMessageUseCase.migrationMessageFor).
// Checked once the proposal already exists (rather than eagerly re-proposing on every keystroke in
// the Send form itself) — this is still shown "before they proceed with the send" per the spec,
// since the user still has to tap Confirm/Send on this screen to actually broadcast.
internal fun orchardPrivacyWarningState(usesOrchardInputs: Boolean): OrchardPrivacyWarningState? =
    OrchardPrivacyWarningState(
        title = "This send requires spending Orchard funds",
        body = "We recommend migrating your funds first to avoid leaking the transaction amount on-chain.",
    ).takeIf { usesOrchardInputs }

internal fun orchardPrivacyWarningButtonStyle(usesOrchardInputs: Boolean): ButtonStyle? =
    ButtonStyle.DESTRUCTIVE1.takeIf { usesOrchardInputs }

// Spec §8 bottom sheet shown on entry to Review when the proposal spends Orchard notes: warns the
// user that sending now (pre-migration) leaks the amount at the turnstile. Extracted as a pure
// builder so the copy, styles, and button wiring are testable without the whole VM (mirrors
// orchardPrivacyWarningState above). "Continue anyway" is destructive-outline over the dark
// "Cancel", matching the Figma order (primary rendered first/top by ZashiConfirmationBottomSheet).
internal fun orchardWarningSheetState(
    usesOrchardInputs: Boolean,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
): ZashiConfirmationState? =
    ZashiConfirmationState(
        icon = R.drawable.ic_reset_zashi_warning,
        title = stringRes(R.string.send_orchardWarning_title),
        message = stringRes(R.string.send_orchardWarning_message),
        primaryAction =
            ButtonState(
                text = stringRes(R.string.send_orchardWarning_continue),
                style = ButtonStyle.DESTRUCTIVE1,
                onClick = onContinue,
            ),
        secondaryAction =
            ButtonState(
                text = stringRes(R.string.send_orchardWarning_cancel),
                style = ButtonStyle.PRIMARY,
                onClick = onCancel,
            ),
        onBack = onCancel,
    ).takeIf { usesOrchardInputs }

internal fun unavailableReview(
    @androidx.annotation.StringRes reason: Int = R.string.private_review_unavailable_title,
    onBack: () -> Unit,
) = ReviewTransactionState(
    title = stringRes(R.string.send_review),
    items = listOf(
        MessageState(
            title = stringRes(reason),
            message = stringRes(R.string.private_review_unavailable_message),
        )
    ),
    primaryButton = ButtonState(text = stringRes(R.string.general_back), onClick = onBack),
    onBack = onBack,
)

internal fun SendTransactionProposal.publicPaymentNotice(): PublicPaymentNotice? =
    when (destination) {
        is WalletAddress.TPQ -> PublicPaymentNotice(postQuantum = true)
        is WalletAddress.Transparent, is WalletAddress.Tex -> PublicPaymentNotice(postQuantum = false)
        is WalletAddress.Unified -> if (proposal.hasTransparentPayment()) PublicPaymentNotice(false) else null
        else -> null
    }
