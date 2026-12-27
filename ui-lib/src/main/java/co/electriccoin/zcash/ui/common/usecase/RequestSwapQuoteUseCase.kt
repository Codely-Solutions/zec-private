package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.IncomingOwner
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.NATIVE_ZEC_DECIMALS
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.ZecSwapComposition
import co.electriccoin.zcash.wallet.foundation.FundingCapability
import co.electriccoin.zcash.ui.common.model.RecipientAddressPolicy
import co.electriccoin.zcash.ui.common.model.paymentRecipient
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.QuoteRequestDiagnostics
import co.electriccoin.zcash.ui.common.provider.QuoteRequestStage
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.math.BigDecimal

class RequestSwapQuoteUseCase(
    private val navigationRouter: NavigationRouter,
    private val navigateToErrorUseCase: NavigateToErrorUseCase,
    private val swapRepository: SwapRepository,
    private val zashiProposalRepository: ZashiProposalRepository,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val accountDataSource: AccountDataSource,
    private val synchronizerProvider: SynchronizerProvider,
    private val review: PreparePaymentReviewUseCase,
    private val diagnostics: QuoteRequestDiagnostics = QuoteRequestDiagnostics(),
) {
    internal suspend fun captureWarningOwner(): PaymentDraftOwner? {
        val account = accountDataSource.allAccounts.value?.singleOrNull { it.isSelected }
        val origin = navigationRouter.origins?.captureOrigin(SwapQuoteArgs::class)
        if (account == null || origin == null) return null
        val job = currentCoroutineContext()[Job]
        return review.captureSwap(account) { job?.isActive == true }?.let { owner ->
            PaymentDraftOwner(account, origin.entryId, owner.permitsWallet, owner.permits)
                .takeIf { origin.isCurrent() }
        }
    }

    suspend fun requestExactInput(
        amount: BigDecimal,
        address: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: () -> Boolean,
        contactNetwork: String? = null
    ) {
        val recipient = validatedRecipient(
            address, selectedAsset, contactNetwork, canNavigateToSwapQuote, allowPaymentAmount = false
        ) ?: return
        captureFundingOwner(canNavigateToSwapQuote)?.run {
            val owner = this
            val newAddress = requestFreshAddress() ?: return
            if (owner.permits()) {
                requestQuote(
                    requestQuote = {
                        swapRepository.requestExactInputQuote(
                            amount = amount,
                            address = recipient,
                            refundAddress = newAddress,
                            destinationAsset = selectedAsset,
                            slippage = slippage,
                            permitsWallet = owner.permitsWallet,
                        )
                    },
                    funding = ZecSwapComposition.funding(EXACT_INPUT),
                    owner = owner,
                    canNavigateToSwapQuote = canNavigateToSwapQuote
                )
            }
        }
    }

    suspend fun requestExactOutput(
        amount: BigDecimal,
        address: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: () -> Boolean,
        contactNetwork: String? = null
    ) {
        val recipient = validatedRecipient(address, selectedAsset, contactNetwork, canNavigateToSwapQuote) ?: return
        captureFundingOwner(canNavigateToSwapQuote)?.run {
            val owner = this
            val newAddress = requestFreshAddress() ?: return
            if (owner.permits()) {
                requestQuote(
                    requestQuote = {
                        swapRepository.requestExactOutputQuote(
                            amount = amount,
                            address = recipient,
                            refundAddress = newAddress,
                            destinationAsset = selectedAsset,
                            slippage = slippage,
                            permitsWallet = owner.permitsWallet,
                        )
                    },
                    funding = ZecSwapComposition.funding(EXACT_OUTPUT),
                    owner = owner,
                    canNavigateToSwapQuote = canNavigateToSwapQuote
                )
            }
        }
    }

    suspend fun requestFlexInputIntoZec(
        amount: BigDecimal,
        refundAddress: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: () -> Boolean,
        contactNetwork: String? = null
    ) {
        val refund = validatedRecipient(
            refundAddress, selectedAsset, contactNetwork, canNavigateToSwapQuote, allowPaymentAmount = false
        ) ?: return
        val original = quoteOwner()
        original?.run {
            val owner = this
            val newAddress = requestFreshAddress() ?: return
            if (owner.permits()) {
                requestQuote(
                    requestQuote = {
                        swapRepository
                            .requestFlexInputIntoZec(
                                amount = amount,
                                refundAddress = refund,
                                destinationAddress = newAddress,
                                originAsset = selectedAsset,
                                slippage = slippage,
                                owner = IncomingOwner(owner.account, owner.permitsWallet)
                            )
                    },
                    owner = owner,
                    funding = ZecSwapComposition.funding(FLEX_INPUT),
                    canNavigateToSwapQuote = canNavigateToSwapQuote
                )
            }
        }
    }

    private suspend fun quoteOwner(): PaymentDraftOwner? {
        val approved = currentCoroutineContext()[PaymentDraftOwner]
        if (approved != null) return approved.takeIf { it.permits() }
        val request = currentCoroutineContext()[Job]
        return review.captureSwap(accountDataSource.getSelectedAccount()) { request?.isActive == true }
    }

    private suspend fun PaymentDraftOwner.requestFreshAddress(): String? =
        try {
            diagnostics.trace(QuoteRequestStage.FRESH_ADDRESS) {
                withContext(this@requestFreshAddress) {
                    this@requestFreshAddress.requireCurrent()
                    accountDataSource.requestNextShieldedAddress(requireFresh = true)
                }
            }
        } catch (e: FreshShieldedAddressUnavailableException) {
            if (permits()) navigateToErrorUseCase(ErrorArgs.General(e))
            null
        }

    private suspend fun validatedRecipient(
        value: String,
        selectedAsset: SwapAsset,
        contactNetwork: String?,
        canNavigate: () -> Boolean,
        allowPaymentAmount: Boolean = true
    ): String? {
        val validation = validateSwapRecipient(
            value, selectedAsset.chainTicker, selectedAsset.tokenTicker, contactNetwork, allowPaymentAmount
        )
        val address = validation.input?.address
        val syntax = address?.let { RecipientAddressPolicy.validate(it, selectedAsset.chainTicker.lowercase()) }
        val needsSdk = (syntax as? RecipientAddressPolicy.Validation.Valid)?.requiresZcashSdkValidation == true
        val sdkValid = !needsSdk || withContext(Dispatchers.Default) {
            synchronizerProvider.getSynchronizer().validateAddress(address) !is AddressType.Invalid
        }
        currentCoroutineContext()[PaymentDraftOwner]?.requireCurrent()
        if (validation.isValid && sdkValid) return address
        if (canNavigate()) {
            navigateToErrorUseCase(
                ErrorArgs.General(
                    IllegalArgumentException("Invalid swap recipient for selected asset"),
                    co.electriccoin.zcash.ui.R.string.private_invalid_swap_recipient
                )
            )
        }
        return null
    }

    private suspend fun captureFundingOwner(canNavigate: () -> Boolean): PaymentDraftOwner? {
        val approved = currentCoroutineContext()[PaymentDraftOwner]
        approved?.requireCurrent()
        val account = approved?.account ?: accountDataSource.getSelectedAccount()
        if (account.isSpendable) return quoteOwner()
        if (canNavigate()) {
            swapRepository.clearQuote()
            zashiProposalRepository.clear()
            keystoneProposalRepository.clear()
            ledgerProposalPipeline.clear()
            navigateToErrorUseCase(ErrorArgs.General(AccountOperationUnsupportedException.viewOnly()))
        }
        return null
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun requestQuote(
        requestQuote: suspend () -> Unit,
        funding: FundingCapability,
        canNavigateToSwapQuote: () -> Boolean,
        owner: PaymentDraftOwner? = null,
    ) = withContext(Dispatchers.Default) {
        if (owner?.permits() == false) return@withContext
        requestQuote()

        val result = swapRepository.quote.first { it != null && it != SwapQuoteData.Loading } ?: return@withContext

        if (owner?.permits() == false) return@withContext
        if (result is SwapQuoteData.Success) {
            val error = compositionError(result)
            if (error != null) {
                if (canNavigateToSwapQuote()) {
                    swapRepository.clearQuote()
                    navigateToErrorUseCase(ErrorArgs.General(error))
                }
                return@withContext
            }
        }

        if (result is SwapQuoteData.Success && funding == FundingCapability.LOCAL_TRANSACTION) {
            val original = checkNotNull(owner)
            if (!prepareLocalPayment(result, original)) return@withContext
        }

        if (owner?.permits() != false && swapRepository.markReviewReady(result) && canNavigateToSwapQuote()) {
            swapRepository.deliverReview(navigationRouter, result, owner?.entryId, canNavigateToSwapQuote)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun prepareLocalPayment(result: SwapQuoteData.Success, original: PaymentDraftOwner): Boolean {
        val permits = { original.permits() && swapRepository.quote.value === result }
        val owner = PaymentDraftOwner(original.account, null, original.permitsWallet, permits)
        return try {
            val ready = diagnostics.trace(QuoteRequestStage.PROPOSAL) {
                val quote = result.quote
                check(quote.mode != FLEX_INPUT) { "Incoming swaps use external funding." }
                val amount = quote.amountIn.toExactQuoteZatoshi()
                require(quote.amountIn.movePointLeft(NATIVE_ZEC_DECIMALS).compareTo(quote.amountInFormatted) == 0) {
                    "The displayed ZEC amount differs from the payment"
                }
                val send = ZecSend(
                    destination = synchronizerProvider.getSynchronizer().paymentRecipient(
                        quote.depositAddress.address, owner.account, amount, hasMemo = false
                    ),
                    amount = amount,
                    memo = Memo(""),
                    proposal = null,
                )
                review.prepareSwap(owner, PaymentDraft.Swap(send, quote), result)
            }
            if (!ready && permits()) swapRepository.clearIfCurrent(result)
            ready && permits()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (permits() && swapRepository.clearIfCurrent(result)) {
                when (error) {
                    is TexUnsupportedOnKSException ->
                        navigationRouter.forward(TEXUnsupportedArgs(isLedger = owner.account is LedgerAccount))
                    is InsufficientFundsException -> navigationRouter.forward(InsufficientFundsArgs)
                    else -> navigateToErrorUseCase(ErrorArgs.General(error))
                }
            }
            false
        }
    }

}

private fun compositionError(result: SwapQuoteData.Success): IllegalArgumentException? = try {
    ZecSwapComposition.validate(result.quote)
    null
} catch (error: IllegalArgumentException) {
    error
}

private fun BigDecimal.toExactQuoteZatoshi(): Zatoshi =
    try {
        Zatoshi(longValueExact())
    } catch (e: ArithmeticException) {
        throw InvalidSwapQuoteAmountException(this, e)
    }

private class InvalidSwapQuoteAmountException(
    val amount: BigDecimal,
    cause: ArithmeticException
) : IllegalArgumentException("Swap quote amount must be an exact zatoshi value: $amount", cause)
