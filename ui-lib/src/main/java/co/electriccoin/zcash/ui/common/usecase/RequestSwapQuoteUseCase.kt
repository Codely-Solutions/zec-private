package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.ext.Conversions.ZEC_FORMATTER
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.forwardFrom
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.ZecSwapComposition
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.near.toExactNearQuoteAmountOrNull
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.RecipientAddressPolicy
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.provider.QuoteRequestDiagnostics
import co.electriccoin.zcash.ui.common.provider.QuoteRequestStage
import co.electriccoin.zcash.ui.common.provider.SwapRequestAdmission
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.IncomingSwapOwner
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapAssetsUnavailableException
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.swap.mismatch.toMismatchArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicReference

// Keeps the three request modes and their common admission and proposal paths together.
@Suppress("TooManyFunctions")
class RequestSwapQuoteUseCase(
    private val navigationRouter: NavigationRouter,
    private val navigateToErrorUseCase: NavigateToErrorUseCase,
    private val swapRepository: SwapRepository,
    private val zashiProposalRepository: ZashiProposalRepository,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val accountDataSource: AccountDataSource,
    private val synchronizerProvider: SynchronizerProvider,
    private val appAccessSession: AppAccessSession,
    private val diagnostics: QuoteRequestDiagnostics = QuoteRequestDiagnostics(),
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) {
    private val latestRequest = AtomicReference<RequestOwner?>()

    internal fun captureNavigationOwnership(caller: Job?): () -> Boolean {
        val request = latestRequest.get()
        return { request != null && request.caller === caller && ownsRequest(request) }
    }

    private suspend fun runRequest(sourceEntryId: String?, block: suspend QuoteNavigation.() -> Unit) {
        val entry = sourceEntryId?.let { source ->
            navigationRouter.activeEntry.value?.takeIf { it.id == source && it.hostResumed }
        }
        val grant = appAccessSession.grant.value ?: return
        val walletToken = walletWriteAccess.token()
        if ((sourceEntryId != null && entry == null) || !walletWriteAccess.permits(walletToken)) return
        val caller = currentCoroutineContext().job
        coroutineScope {
            val request = RequestOwner(caller, coroutineContext.job, entry, grant, walletToken)
            latestRequest.getAndSet(request)?.let { previous ->
                previous.child.cancel()
                // Retire the previous review before the successor can suspend during validation.
                swapRepository.clearQuote()
            }
            val monitor = launch {
                val accessChanges = combine(appAccessSession.grant, walletWriteAccess.admissionChanges) { _, _ -> Unit }
                val ownershipChanges = if (entry == null) accessChanges else {
                    combine(accessChanges, navigationRouter.activeEntry) { _, _ -> Unit }
                }
                ownershipChanges.first { !ownsRequest(request) }
                request.child.cancel()
            }
            try {
                QuoteNavigation(sourceEntryId, request).block()
            } finally {
                monitor.cancel()
            }
        }
    }

    private class RequestOwner(
        val caller: Job,
        val child: Job,
        val entry: ActiveNavigationEntry?,
        val grant: AppAccessSession.Grant,
        val walletToken: Long,
    )

    private fun ownsRequest(request: RequestOwner): Boolean =
        latestRequest.get() === request && appAccessSession.permits(request.grant) &&
            walletWriteAccess.permits(request.walletToken) && request.entry?.let { original ->
                navigationRouter.activeEntry.value?.let {
                    it.id == original.id && it.routeActivation == original.routeActivation
                } == true
            } != false

    private inner class QuoteNavigation(private val sourceEntryId: String?, private val request: RequestOwner) {
        val walletToken get() = request.walletToken

        suspend fun fundingOwner(): FundingOwner? {
            val account = accountDataSource.getSelectedAccount()
            val selection = accountDataSource.confirmSelection(account)
            val permits = {
                appAccessSession.permits(request.grant) && walletWriteAccess.permits(request.walletToken) &&
                    selection?.canOperate() == true
            }
            val failure = when {
                !isCurrent() || !permits() -> IllegalStateException(QUOTE_ACCOUNT_CHANGED)
                !account.isSpendable -> AccountOperationUnsupportedException.viewOnly()
                else -> return FundingOwner(account, permits)
            }
            error(ErrorArgs.General(failure))
            return null
        }

        fun isCurrent() = ownsRequest(request) && !request.child.isCancelled

        suspend fun dispatch(fundingOwner: FundingOwner?, block: suspend () -> Unit) {
            val admission = SwapRequestAdmission(
                canSend = { isCurrent() && request.child.isActive && fundingOwner?.permits?.invoke() != false },
                quoteParent = request.child,
            )
            withContext(admission) {
                if (!admission.permits()) throw CancellationException("Swap quote owner changed")
                block()
            }
        }

        fun forward(onDiscarded: (() -> Unit)? = null, route: () -> Any?) =
            navigationRouter.forwardFrom(sourceEntryId, ::isCurrent, onDiscarded, route)

        fun error(args: ErrorArgs) {
            navigateToErrorUseCase(args) { route -> forward { route } }
        }
    }

    private data class FundingOwner(
        val account: WalletAccount,
        val permits: () -> Boolean,
    )

    suspend fun requestExactInput(
        amount: BigDecimal,
        address: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: suspend () -> Boolean,
        contactNetwork: String? = null,
        sourceEntryId: String? = null,
    ) = runRequest(sourceEntryId) {
        if (!isValidQuoteAmount(amount, ZEC_FORMATTER.maximumFractionDigits, canNavigateToSwapQuote)) return@runRequest
        val recipient = validatedRecipient(
            address, selectedAsset, contactNetwork, canNavigateToSwapQuote, allowPaymentAmount = false
        ) ?: return@runRequest
        val owner = fundingOwner() ?: return@runRequest
        val newAddress = requestFreshAddress(canNavigateToSwapQuote, owner.account) {
            isCurrent() && owner.permits()
        }
            ?: return@runRequest
        if (!owner.permits()) return@runRequest
        requestQuote(
            requestQuote = {
                swapRepository.requestExactInputQuote(
                    amount = amount,
                    address = recipient,
                    refundAddress = newAddress,
                    destinationAsset = selectedAsset,
                    slippage = slippage
                )
            },
            fundingOwner = owner,
            canNavigateToSwapQuote = canNavigateToSwapQuote
        )
    }

    suspend fun requestExactOutput(
        amount: BigDecimal,
        address: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: suspend () -> Boolean,
        contactNetwork: String? = null,
        sourceEntryId: String? = null,
    ) = runRequest(sourceEntryId) {
        if (!isValidQuoteAmount(amount, selectedAsset.decimals, canNavigateToSwapQuote)) return@runRequest
        val recipient = validatedRecipient(address, selectedAsset, contactNetwork, canNavigateToSwapQuote)
            ?: return@runRequest
        val owner = fundingOwner() ?: return@runRequest
        val newAddress = requestFreshAddress(canNavigateToSwapQuote, owner.account) {
            isCurrent() && owner.permits()
        }
            ?: return@runRequest
        if (!owner.permits()) return@runRequest
        requestQuote(
            requestQuote = {
                swapRepository.requestExactOutputQuote(
                    amount = amount,
                    address = recipient,
                    refundAddress = newAddress,
                    destinationAsset = selectedAsset,
                    slippage = slippage
                )
            },
            fundingOwner = owner,
            canNavigateToSwapQuote = canNavigateToSwapQuote
        )
    }

    suspend fun requestFlexInputIntoZec(
        amount: BigDecimal,
        refundAddress: String,
        selectedAsset: SwapAsset,
        slippage: BigDecimal,
        canNavigateToSwapQuote: suspend () -> Boolean,
        contactNetwork: String? = null,
        sourceEntryId: String? = null,
    ) = runRequest(sourceEntryId) {
        if (!isValidQuoteAmount(amount, selectedAsset.decimals, canNavigateToSwapQuote)) return@runRequest
        val refund = validatedRecipient(
            refundAddress, selectedAsset, contactNetwork, canNavigateToSwapQuote, allowPaymentAmount = false
        ) ?: return@runRequest
        val token = walletToken
        val owner = IncomingSwapOwner(accountDataSource.getSelectedAccount(), token)
        val newAddress = requestFreshAddress(canNavigateToSwapQuote, owner.account, this::isCurrent)
            ?: return@runRequest
        if (!walletWriteAccess.permits(token)) return@runRequest
        requestQuote(
            requestQuote = {
                swapRepository
                    .requestFlexInputIntoZec(
                        amount = amount,
                        refundAddress = refund,
                        destinationAddress = newAddress,
                        originAsset = selectedAsset,
                        slippage = slippage,
                        owner = owner,
                    )
            },
            canNavigateToSwapQuote = { canNavigateToSwapQuote() && walletWriteAccess.permits(token) }
        )
    }

    private suspend fun QuoteNavigation.isValidQuoteAmount(
        amount: BigDecimal,
        decimals: Int,
        canNavigate: suspend () -> Boolean,
    ): Boolean {
        if (amount.toExactNearQuoteAmountOrNull(decimals) != null) return true
        if (canNavigate()) {
            val failure = IllegalArgumentException("Quote amount must be a positive whole number of base units")
            error(ErrorArgs.General(failure))
        }
        return false
    }

    private suspend fun QuoteNavigation.requestFreshAddress(
        canNavigate: suspend () -> Boolean,
        account: WalletAccount,
        canRotate: () -> Boolean,
    ): String? =
        try {
            diagnostics.trace(QuoteRequestStage.FRESH_ADDRESS) {
                accountDataSource.requestNextShieldedAddress(
                    requireFresh = true,
                    account = account,
                    canRotate = canRotate,
                )
            }
        } catch (e: FreshShieldedAddressUnavailableException) {
            currentCoroutineContext().ensureActive()
            if (canNavigate()) error(ErrorArgs.General(e))
            null
        }

    private suspend fun QuoteNavigation.validatedRecipient(
        value: String,
        selectedAsset: SwapAsset,
        contactNetwork: String?,
        canNavigate: suspend () -> Boolean,
        allowPaymentAmount: Boolean = true
    ): String? {
        val validation = validateSwapRecipient(
            value, selectedAsset.chainTicker, selectedAsset.tokenTicker, contactNetwork, allowPaymentAmount,
            tokenContract = selectedAsset.contractAddress,
        )
        val address = validation.input?.address
        val syntax = address?.let { RecipientAddressPolicy.validate(it, selectedAsset.chainTicker.lowercase()) }
        val needsSdk = (syntax as? RecipientAddressPolicy.Validation.Valid)?.requiresZcashSdkValidation == true
        val sdkValid = !needsSdk || withContext(Dispatchers.Default) {
            synchronizerProvider.getSynchronizer().validateAddress(address) !is AddressType.Invalid
        }
        currentCoroutineContext().ensureActive()
        if (validation.isValid && sdkValid) return address
        if (canNavigate()) {
            error(
                ErrorArgs.General(IllegalArgumentException("Invalid swap recipient for selected asset"))
            )
        }
        return null
    }

    private suspend fun QuoteNavigation.requestQuote(
        requestQuote: suspend () -> Unit,
        canNavigateToSwapQuote: suspend () -> Boolean,
        fundingOwner: FundingOwner? = null,
    ) {
        currentCoroutineContext().ensureActive()
        dispatch(fundingOwner, requestQuote)

        val result = swapRepository.quote.filterNotNull().first { it != SwapQuoteData.Loading }
        currentCoroutineContext().ensureActive()

        try {
            val mismatchArgs = (result as? SwapQuoteData.Error)?.toMismatchArgs()
            if (mismatchArgs != null) {
                if (canNavigateToSwapQuote()) {
                    currentCoroutineContext().ensureActive()
                    forward(onDiscarded = { swapRepository.clearQuote(result) }) {
                        swapRepository.consumeReview(result)?.let {
                            swapRepository.clearQuote(result)
                            mismatchArgs
                        }
                    }
                } else {
                    swapRepository.clearQuote(result)
                }
                return
            }
            if (result is SwapQuoteData.Success && !prepareForReview(result, fundingOwner, canNavigateToSwapQuote)) {
                return
            }

            currentCoroutineContext().ensureActive()
            navigateToPreparedReview(result, fundingOwner, canNavigateToSwapQuote)
        } catch (e: CancellationException) {
            retirePreparedReview(result)
            throw e
        }
    }

    private suspend fun QuoteNavigation.prepareForReview(
        result: SwapQuoteData.Success,
        owner: FundingOwner?,
        canNavigate: suspend () -> Boolean
    ): Boolean {
        currentCoroutineContext().ensureActive()
        return swapRepository.quote.value === result && validateComposition(result, canNavigate) &&
            (owner == null || prepareProposal(result, owner, canNavigate))
    }

    private suspend fun QuoteNavigation.validateComposition(
        result: SwapQuoteData.Success,
        canNavigate: suspend () -> Boolean,
    ): Boolean =
        try {
            ZecSwapComposition.validate(result.quote)
            true
        } catch (e: IllegalArgumentException) {
            if (canNavigate() && swapRepository.quote.value === result) {
                swapRepository.clearQuote(result)
                error(ErrorArgs.General(e))
            }
            false
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun QuoteNavigation.prepareProposal(
        result: SwapQuoteData.Success,
        owner: FundingOwner,
        canNavigate: suspend () -> Boolean
    ): Boolean =
        try {
            check(owner.permits()) { QUOTE_ACCOUNT_CHANGED }
            val proposal = diagnostics.trace(QuoteRequestStage.PROPOSAL) { createProposal(result.quote, owner.account) }
            result.bindLocalFunding(proposal, owner.permits)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: TexUnsupportedOnKSException) {
            val isLedger = owner.account is LedgerAccount
            onPreparationFailure(result, canNavigate) {
                forward { TEXUnsupportedArgs(isLedger = isLedger) }
            }
            false
        } catch (_: InsufficientFundsException) {
            onPreparationFailure(result, canNavigate) { forward { InsufficientFundsArgs } }
            false
        } catch (e: Exception) {
            onPreparationFailure(result, canNavigate) { error(ErrorArgs.General(e)) }
            false
        }

    private suspend fun onPreparationFailure(
        result: SwapQuoteData,
        canNavigate: suspend () -> Boolean,
        navigate: () -> Unit,
    ) {
        currentCoroutineContext().ensureActive()
        if (swapRepository.quote.value !== result) return
        discardPreparedSwap(result, zashiProposalRepository, keystoneProposalRepository, ledgerProposalPipeline)
        swapRepository.clearQuote(result)
        if (canNavigate()) navigate()
    }

    private suspend fun QuoteNavigation.navigateToPreparedReview(
        result: SwapQuoteData,
        owner: FundingOwner?,
        canNavigateToSwapQuote: suspend () -> Boolean,
    ) {
        if (!canNavigateToSwapQuote()) {
            retirePreparedReview(result)
            return
        }
        currentCoroutineContext().ensureActive()
        when {
            result is SwapQuoteData.Success && owner != null && !owner.permits() -> {
                onPreparationFailure(result, canNavigateToSwapQuote) {
                    error(ErrorArgs.General(IllegalStateException(QUOTE_ACCOUNT_CHANGED)))
                }
            }
            result is SwapQuoteData.Success && !swapRepository.markReviewReady(result) -> {
                if (swapRepository.quote.value === result && !swapRepository.isReviewCurrent(result)) {
                    onPreparationFailure(result, canNavigateToSwapQuote) {
                        error(ErrorArgs.General(SwapAssetsUnavailableException()))
                    }
                }
            }
            else -> forward(onDiscarded = { retirePreparedReview(result) }) { takePreparedReview(result, owner) }
        }
    }

    private fun takePreparedReview(result: SwapQuoteData, owner: FundingOwner?): SwapQuoteArgs? {
        val ownerMatches = result !is SwapQuoteData.Success || owner?.permits?.invoke() != false
        if (ownerMatches && swapRepository.consumeReview(result) != null) return SwapQuoteArgs
        if (result is SwapQuoteData.Success && (!ownerMatches || !swapRepository.isReviewCurrent(result))) {
            retirePreparedReview(result)
        }
        return null
    }

    private fun retirePreparedReview(result: SwapQuoteData) {
        if (result is SwapQuoteData.Success) {
            discardPreparedSwap(result, zashiProposalRepository, keystoneProposalRepository, ledgerProposalPipeline)
        }
        swapRepository.clearQuote(result)
    }

    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    private suspend fun createProposal(quote: SwapQuote, account: WalletAccount): SwapTransactionProposal {
        account.requireSpendable()
        val send =
            ZecSend(
                destination = getWalletAddress(quote.depositAddress.address),
                amount = quote.amountIn.toExactQuoteZatoshi(),
                memo = Memo(""),
                proposal = null
            )

        return when (account) {
            is KeystoneAccount -> {
                val proposal = when (quote.mode) {
                    EXACT_INPUT -> keystoneProposalRepository.createExactInputSwapProposal(send, quote, account)
                    EXACT_OUTPUT -> keystoneProposalRepository.createExactOutputSwapProposal(send, quote, account)
                    FLEX_INPUT -> throw UnsupportedOperationException("Flex input swap not supported")
                }
                keystoneProposalRepository.createPCZTFromProposal(account)
                proposal
            }

            is LedgerAccount -> {
                val proposal = when (quote.mode) {
                    EXACT_INPUT -> ledgerProposalPipeline.createExactInputSwapProposal(send, quote, account)
                    EXACT_OUTPUT -> ledgerProposalPipeline.createExactOutputSwapProposal(send, quote, account)
                    FLEX_INPUT -> throw UnsupportedOperationException("Flex input swap not supported")
                }
                ledgerProposalPipeline.createPCZTFromProposal()
                proposal
            }

            is ViewOnlyAccount -> {
                throw AccountOperationUnsupportedException.viewOnly()
            }

            is ZodlAccount -> {
                when (quote.mode) {
                    EXACT_INPUT -> zashiProposalRepository.createExactInputSwapProposal(send, quote, account)
                    EXACT_OUTPUT -> zashiProposalRepository.createExactOutputSwapProposal(send, quote, account)
                    FLEX_INPUT -> throw UnsupportedOperationException("Flex input swap not supported")
                }
            }
        }
    }

    private suspend fun getWalletAddress(address: String): WalletAddress =
        when (val result = synchronizerProvider.getSynchronizer().validateAddress(address)) {
            AddressType.Shielded -> WalletAddress.Sapling.new(address)
            AddressType.Tex -> WalletAddress.Tex.new(address)
            AddressType.Transparent -> WalletAddress.Transparent.new(address)
            AddressType.Unified -> WalletAddress.Unified.new(address)
            is AddressType.Invalid -> throw IllegalStateException(result.reason)
        }
}

private const val QUOTE_ACCOUNT_CHANGED = "The wallet account for this quote changed. Request a new quote."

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
