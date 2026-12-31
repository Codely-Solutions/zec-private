package co.electriccoin.zcash.ui.screen.swap.quote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.ext.convertZatoshiToZec
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.screen.reviewtransaction.PublicInputWarning
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.GiftCardAddressNotAllowedException
import co.electriccoin.zcash.ui.common.datasource.QuoteLowAmountException
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.IndependentPriceCheck
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.zcash.getTotal
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesUsd
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesZatoshi
import co.electriccoin.zcash.ui.common.model.zcash.getTotalUsd
import co.electriccoin.zcash.ui.common.provider.IndependentPriceProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.CancelSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import co.electriccoin.zcash.ui.screen.swap.orconfirmation.BoundDepositArgs
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import kotlin.time.Clock

internal class SwapQuoteVM(
    observeProposal: ObserveProposalUseCase,
    observeSelectedWalletAccount: ObserveSelectedWalletAccountUseCase,
    @Suppress("UNUSED_PARAMETER") applicationStateProvider: ApplicationStateProvider,
    private val swapRepository: SwapRepository,
    private val cancelSwapQuote: CancelSwapQuoteUseCase,
    private val cancelSwap: CancelSwapUseCase,
    private val swapQuoteSuccessMapper: SwapQuoteVMMapper,
    private val submitProposal: SubmitProposalUseCase,
    private val navigationRouter: NavigationRouter,
    private val independentPrices: IndependentPriceProvider,
    private val reviews: ReviewedPaymentStore? = null,
    private val entryId: String = "",
) : ViewModel() {
    private companion object {
        const val PRICE_CLOCK_INTERVAL_MILLIS = 1_000L
        const val PRICE_REVIEW_BUDGET_MILLIS = 8_000L
    }

    private class Dismissal(val quote: SwapQuoteData?)
    private var closing: Dismissal? = null
    internal val publicInputs = PublicInputWarning()
    private var visit: ScreenVisit? = null

    internal fun onVisit(current: ScreenVisit?) {
        if (current !== visit) closing = null
        visit = current
    }
    private val priceCheck = MutableStateFlow<BoundPriceCheck?>(null)
    private val clock = flow {
        while (true) {
            emit(Clock.System.now().toEpochMilliseconds())
            delay(PRICE_CLOCK_INTERVAL_MILLIS)
        }
    }

    private val unavailableReview = unavailableSwapReview { closeQuote { navigationRouter.back() } }

    val state: StateFlow<SwapQuoteState?> =
        combine(
            swapRepository.quote,
            observeProposal.observeNullable(),
            observeSelectedWalletAccount.require(),
            priceCheck,
            clock,
        ) { quote, proposal, account, check, now ->
            when (quote) {
                null -> unavailableReview
                SwapQuoteData.Loading -> null
                is SwapQuoteData.Error -> createErrorState(quote.mode, quote.exception)
                is SwapQuoteData.Success -> {
                    val funding = proposal.forQuoteMode(quote.quote)
                    val bound = funding?.let { reviews?.findSwap(it, quote) }
                    val unavailable = if (quote.quote.mode == FLEX_INPUT) {
                        quote.incoming?.permits() != true
                    } else {
                        reviews != null && bound == null
                    }
                    if (unavailable) {
                        if (quote.quote.mode == FLEX_INPUT) unavailableReview else revokedReview(quote)
                    } else {
                        createState(funding, quote, bound?.owner?.account ?: account, check, now)
                    }
                }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = unavailableReview.takeIf { swapRepository.quote.value == null }
        )

    init {
        viewModelScope.launch {
            combine(swapRepository.quote, observeProposal.observeNullable()) { result, proposal ->
                val quote = (result as? SwapQuoteData.Success)?.quote
                quote to quote?.let { proposal.forQuoteMode(it) }
            }.distinctUntilChanged { old, new -> old.first === new.first && old.second === new.second }
                .collectLatest { (quote, proposal) ->
                    if (quote == null) {
                        priceCheck.value = null
                    } else {
                        val fee = quote.getTotalFeesZatoshi(proposal?.proposal)
                            .convertZatoshiToZec()
                        priceCheck.value = BoundPriceCheck(quote, fee, IndependentPriceCheck.Checking)
                        // The transport can finish cancellation after the review deadline.
                        // Cancel it without making the review wait for its cleanup.
                        val request = viewModelScope.async { independentPrices.check(quote, fee) }
                        val checked = try {
                            // A cancelled client request must not strand the quote in Checking.
                            runCatchingWhileActive {
                                withTimeoutOrNull(PRICE_REVIEW_BUDGET_MILLIS) { request.await() }
                            }.getOrNull() ?: IndependentPriceCheck.Unavailable
                        } finally {
                            request.cancel()
                        }
                        priceCheck.value = BoundPriceCheck(quote, fee, checked)
                    }
                }
        }
    }

    private fun revokedReview(quote: SwapQuoteData.Success): SwapQuoteState.Error {
        val original = reviews?.current?.value?.takeIf { it.quote === quote }
        val draft = original?.proposal.forQuoteMode(quote.quote)
        return unavailableSwapReview {
            visit?.let { opened ->
                val current = { opened.isCurrent() && (original == null || reviews.current.value === original) }
                cancelSwapQuote.cancelDisplayedFrom(entryId, current, quote, draft)
            }
        }
    }

    private fun createState(
        proposal: SwapTransactionProposal?,
        quote: SwapQuoteData.Success,
        account: WalletAccount,
        check: BoundPriceCheck?,
        nowMillis: Long,
    ): SwapQuoteState.Success {
        val fee = quote.quote.getTotalFeesZatoshi(proposal?.proposal)
            .convertZatoshiToZec()
        val assessment = check.current(quote.quote, fee, nowMillis)
        fun stillReviewed(): Boolean {
            val now = Clock.System.now()
            val changed = closing?.quote === quote || swapRepository.quote.value !== quote
            if (changed || !quote.canFund()) return false
            val current = priceCheck.value.current(quote.quote, fee, now.toEpochMilliseconds())
            return current == assessment && current != IndependentPriceCheck.Checking
        }
        return swapQuoteSuccessMapper.createState(
            state = SwapQuoteInternalState(proposal, quote.quote, account),
            onBack = {
                val opened = visit
                if (opened != null && swapRepository.quote.value === quote) {
                    closeQuote { cancelSwapQuote.cancelDisplayedFrom(entryId, opened::isCurrent, quote, proposal) }
                }
            },
            onSubmitQuoteClick = { if (stillReviewed()) onSubmitQuoteClick(proposal, quote, ::stillReviewed) },
            onNavigateToOnRampSwap = { if (stillReviewed()) onNavigateToOnRampSwap(quote) },
            priceCheck = assessment,
            expired = { !quote.canFund() },
            onExpiredBack = {
                visit?.let { active ->
                    cancelSwapQuote.cancelExpiredFrom(entryId, active::isCurrent, quote, proposal)
                }
            },
        )
    }

    private fun onNavigateToOnRampSwap(expected: SwapQuoteData.Success) {
        if (swapRepository.quote.value === expected && expected.canFund() && expected.incoming?.permits() == true) {
            navigationRouter.forward(BoundDepositArgs(expected.publicationId))
        }
    }

    private fun createErrorState(
        mode: SwapMode,
        exception: Exception,
    ): SwapQuoteState.Error {
        val message =
            when (exception) {
                is GiftCardAddressNotAllowedException -> {
                    stringRes(R.string.swap_error_giftCardLink)
                }

                is QuoteLowAmountException -> {
                    stringRes(
                        R.string.swap_quote_error_too_low_try_at_least,
                        stringResByCurrencyNumber(
                            amount = exception.amountFormatted,
                            ticker = exception.asset.tokenTicker,
                            minDecimals = 0,
                        )
                    )
                }

                else -> {
                    when (mode) {
                        EXACT_INPUT, FLEX_INPUT -> stringRes(R.string.swap_quoteUnavailableSwap)
                        EXACT_OUTPUT -> stringRes(R.string.swap_quoteUnavailable)
                    }
                }
            }

        return SwapQuoteState.Error(
            icon = imageRes(R.drawable.ic_swap_quote_error),
            title = stringRes(R.string.swapAndPay_quoteUnavailable),
            subtitle = message,
            negativeButton =
                ButtonState(
                    text =
                        when (mode) {
                            EXACT_INPUT, FLEX_INPUT -> stringRes(R.string.swapAndPay_cancelSwap)
                            EXACT_OUTPUT -> stringRes(R.string.swapAndPay_cancelPayment)
                        },
                    onClick = ::onCancelPaymentClick
                ),
            positiveButton =
                ButtonState(
                    text =
                        when (mode) {
                            EXACT_INPUT, FLEX_INPUT -> stringRes(R.string.swapAndPay_editSwap)
                            EXACT_OUTPUT -> stringRes(R.string.swapAndPay_editPayment)
                        },
                    onClick = ::onBack
                ),
            onBack = ::onBack
        )
    }

    private fun onBack() = closeQuote { cancelSwapQuote() }

    private fun closeQuote(action: () -> Unit) {
        val displayed = swapRepository.quote.value
        if (closing?.let { it.quote === displayed } == true) return
        closing = Dismissal(displayed)
        action()
    }

    private fun onSubmitQuoteClick(
        proposal: SwapTransactionProposal?,
        quote: SwapQuoteData.Success,
        stillReviewed: () -> Boolean,
    ) {
        val active = visit
        val store = reviews
        if (active == null || store == null) return
        val expected = proposal?.let { store.findSwap(it, quote) } ?: return
        viewModelScope.launch {
            submitProposal.submitReviewed(expected, entryId, active) { total ->
                val valid = combine(store.active, swapRepository.quote, clock) { owner, displayed, _ ->
                    owner === expected && displayed === quote && stillReviewed()
                }
                publicInputs.confirm(active, total, valid) && stillReviewed()
            }
        }
    }

    private fun onCancelPaymentClick() = closeQuote { cancelSwap() }
}

private fun unavailableSwapReview(onBack: () -> Unit) = SwapQuoteState.Error(
    icon = imageRes(R.drawable.ic_swap_quote_error),
    title = stringRes(R.string.private_review_unavailable_title),
    subtitle = stringRes(R.string.private_review_unavailable_message),
    negativeButton = null,
    positiveButton = ButtonState(
        text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
        onClick = onBack,
    ),
    onBack = onBack,
)

private fun TransactionProposal?.forQuoteMode(quote: SwapQuote): SwapTransactionProposal? =
    (this as? SwapTransactionProposal)?.takeIf { quote.mode != FLEX_INPUT && it.quote === quote }

internal data class SwapQuoteInternalState(
    val proposal: SwapTransactionProposal?,
    val quote: SwapQuote,
    val account: WalletAccount,
) {
    val total: BigDecimal = quote.getTotal(proposal?.proposal)
    val totalUsd: BigDecimal = quote.getTotalUsd(proposal?.proposal)
    val totalFeesZatoshi: Zatoshi = quote.getTotalFeesZatoshi(proposal?.proposal)
    val totalFeesUsd: BigDecimal = quote.getTotalFeesUsd(proposal?.proposal)
}

private data class BoundPriceCheck(
    val quote: SwapQuote,
    val feeZec: BigDecimal,
    val assessment: IndependentPriceCheck,
)

private fun BoundPriceCheck?.current(quote: SwapQuote, fee: BigDecimal, nowMillis: Long): IndependentPriceCheck {
    if (this == null || this.quote !== quote || feeZec.compareTo(fee) != 0) return IndependentPriceCheck.Checking
    val checked = assessment
    return if (checked is IndependentPriceCheck.Compared && checked.validUntilMillis <= nowMillis) {
        IndependentPriceCheck.Unavailable
    } else {
        checked
    }
}
