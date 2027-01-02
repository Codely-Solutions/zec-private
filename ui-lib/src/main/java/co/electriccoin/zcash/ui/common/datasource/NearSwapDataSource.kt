package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.RecipientAddressPolicy
import co.electriccoin.zcash.ui.common.model.SwapAddress
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchException
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import co.electriccoin.zcash.ui.common.model.ZcashSwapAddress
import co.electriccoin.zcash.ui.common.model.ZcashTransparentSwapAddress
import co.electriccoin.zcash.ui.common.model.isZCashAsset
import co.electriccoin.zcash.ui.common.model.toSwapSlippageBpsOrNull
import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import co.electriccoin.zcash.ui.common.model.near.NearSwapQuote
import co.electriccoin.zcash.ui.common.model.near.NearSwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.near.NearTokenDto
import co.electriccoin.zcash.ui.common.model.near.QuoteRequest
import co.electriccoin.zcash.ui.common.model.near.QuoteResponseDto
import co.electriccoin.zcash.ui.common.model.near.RecipientType
import co.electriccoin.zcash.ui.common.model.near.RefundType
import co.electriccoin.zcash.ui.common.model.near.SubmitDepositTransactionRequest
import co.electriccoin.zcash.ui.common.model.near.SwapType
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.NearApiProvider
import co.electriccoin.zcash.ui.common.provider.ResponseWithNearErrorException
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.TokenIconProvider
import co.electriccoin.zcash.ui.common.provider.TokenNameProvider
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector.mayContainGiftCardSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class NearSwapDataSource(
    private val nearApiProvider: NearApiProvider,
    private val tokenIconProvider: TokenIconProvider,
    private val tokenNameProvider: TokenNameProvider,
    private val blockchainProvider: BlockchainProvider,
    private val synchronizerProvider: SynchronizerProvider,
) : SwapDataSource {

    override suspend fun getSupportedTokens(): List<SwapAsset> =
        withContext(Dispatchers.Default) {
            val tokens = nearApiProvider.getSupportedTokens()
            // Check every row before filtering so an unpriced conflict cannot hide.
            val conflicts = tokens.groupBy { it.assetId }.filterValues { hasConflict(it) }.keys
            val safe = tokens.filterNot { it.assetId in conflicts }
            val visible = safe
                // Resolve each label in provider order before merging aliases of one ID.
                .groupBy { Triple(it.symbol, it.blockchain, it.decimals) }
                .values.map { rows -> preferredRow(rows.filter { it.assetId == rows.first().assetId }) }
                .groupBy { it.assetId }
                .values.map { buildSwapAsset(preferredRow(it)) }
            // Unpriced identities stay available to receipt lookup without entering the picker or cache.
            val listed = visible.mapTo(mutableSetOf()) { it.assetId }
            val hidden = safe.distinctBy { it.assetId }
                .filterNot { it.assetId in listed }
                .map { buildSwapAsset(it.copy(price = null)) }
            visible + hidden
        }

    private fun preferredRow(rows: List<NearTokenDto>): NearTokenDto =
        rows.firstOrNull { it.price?.signum() == 1 } ?: rows.first()

    private fun hasConflict(rows: List<NearTokenDto>): Boolean {
        val first = rows.first()
        return rows.any {
            !it.symbol.equals(first.symbol, true) || !it.blockchain.equals(first.blockchain, true) ||
                it.decimals != first.decimals || it.contractAddress != first.contractAddress
        }
    }

    private fun buildSwapAsset(dto: NearTokenDto): SwapAsset =
        NearSwapAsset(
            tokenTicker = dto.symbol,
            tokenName = tokenNameProvider.getName(dto.symbol),
            tokenIcon = tokenIconProvider.getIcon(dto.symbol),
            usdPrice = dto.price?.takeIf { it.signum() > 0 },
            assetId = dto.assetId,
            decimals = dto.decimals,
            contractAddress = dto.contractAddress,
            blockchain = blockchainProvider.getBlockchain(dto.blockchain),
        )

    @Suppress("MagicNumber", "CyclomaticComplexMethod")
    override suspend fun requestQuote(
        swapMode: SwapMode,
        amount: BigDecimal,
        refundAddress: String,
        originAsset: SwapAsset,
        destinationAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal
    ): SwapQuote {
        val slippageToleranceBps = requireNotNull(slippage.toSwapSlippageBpsOrNull()) {
            "Slippage must be between 0 and 30 percent in whole basis points"
        }
        if (mayContainGiftCardSecret(destinationAddress) || mayContainGiftCardSecret(refundAddress)) {
            throw GiftCardAddressNotAllowedException()
        }

        val decimals =
            when (swapMode) {
                SwapMode.EXACT_INPUT, SwapMode.FLEX_INPUT -> originAsset.decimals
                SwapMode.EXACT_OUTPUT -> destinationAsset.decimals
            }

        val shifted = amount.movePointRight(decimals)
        val integer = shifted.toBigInteger().toBigDecimal()
        val normalizedAmount = shifted.round(MathContext(integer.precision(), RoundingMode.DOWN))


        val request =
            QuoteRequest(
                dry = false,
                swapType =
                    when (swapMode) {
                        SwapMode.EXACT_INPUT -> SwapType.EXACT_INPUT
                        SwapMode.FLEX_INPUT -> SwapType.FLEX_INPUT
                        SwapMode.EXACT_OUTPUT -> SwapType.EXACT_OUTPUT
                    },
                slippageTolerance = slippageToleranceBps,
                originAsset = originAsset.assetId,
                depositType = RefundType.ORIGIN_CHAIN,
                destinationAsset = destinationAsset.assetId,
                amount = normalizedAmount,
                refundTo = refundAddress,
                refundType = RefundType.ORIGIN_CHAIN,
                recipient = destinationAddress,
                recipientType = RecipientType.DESTINATION_CHAIN,
                deadline = Clock.System.now() + 2.hours,
                quoteWaitingTimeMs = QUOTE_WAITING_TIME,
                appFees = emptyList()
            )

        val response =
            try {
                nearApiProvider.requestQuote(request)
            } catch (e: ResponseWithNearErrorException) {
                val minimum = bridgeMinimum.matchEntire(e.error.message.trim()) ?: throw e
                val errorAmount = minimum.groupValues[1].toBigDecimal()
                val errorAsset =
                    when (swapMode) {
                        SwapMode.FLEX_INPUT, SwapMode.EXACT_INPUT -> originAsset
                        SwapMode.EXACT_OUTPUT -> destinationAsset
                    }
                throw QuoteLowAmountException(
                    asset = errorAsset,
                    amount = errorAmount,
                    amountFormatted = errorAmount.movePointLeft(errorAsset.decimals)
                )
            }

        // Reject before attaching quote context. An invalid deposit may be a URI with unrelated instructions.
        if (swapMode == SwapMode.FLEX_INPUT) response.requireExternalDeposit(originAsset)
        return try {
            if (response.quoteRequest.swapType != request.swapType) {
                throw SwapQuoteMismatchException.Rejected(
                    type = SwapQuoteMismatchType.SWAP_TYPE,
                    message =
                        "Swap quote type mismatch: requested ${request.swapType} " +
                            "but server returned ${response.quoteRequest.swapType}"
                )
            }
            response.requireFundingTerms(request)
            val addresses = resolveAddresses(response, originAsset, newFunding = true)
            NearSwapQuote(
                response = response,
                originAsset = originAsset,
                destinationAsset = destinationAsset,
                depositAddress = addresses.deposit,
                destinationAddress = addresses.destination,
                refundAddress = addresses.refund,
                expectedSlippageToleranceBps = slippageToleranceBps,
                requestedDeadline = request.deadline,
            ).also { it.requireFundableAmounts() }
        } catch (e: SwapQuoteMismatchException) {
            throw e.withQuoteContext(
                depositAddress = response.quote.depositAddress,
                provider = NEAR_SWAP_PROVIDER
            )
        }
    }

    override suspend fun submitDepositTransaction(txHash: String, depositAddress: String) {
        nearApiProvider.submitDepositTransaction(
            SubmitDepositTransactionRequest(
                txHash = txHash,
                depositAddress = depositAddress
            )
        )
    }

    override suspend fun checkSwapStatus(depositAddress: String, supportedTokens: List<SwapAsset>): SwapQuoteStatus {
        val response = this.nearApiProvider.checkSwapStatus(depositAddress)
        require(response.quoteResponse.quote.depositAddress == depositAddress) { "Swap status reference mismatch" }
        val originAsset =
            findAssetByEchoedId(supportedTokens, response.quoteResponse.quoteRequest.originAsset)
                ?: throw AssetNotFoundException(response.quoteResponse.quoteRequest.originAsset)
        val destinationAsset =
            findAssetByEchoedId(supportedTokens, response.quoteResponse.quoteRequest.destinationAsset)
                ?: throw AssetNotFoundException(response.quoteResponse.quoteRequest.destinationAsset)
        val addresses = resolveAddresses(response.quoteResponse, originAsset, newFunding = false)
        return NearSwapQuoteStatus(
            response = response,
            origin = originAsset,
            destination = destinationAsset,
            depositAddress = addresses.deposit,
            destinationAddress = addresses.destination,
            refundAddress = addresses.refund,
        )
    }

    private fun findAssetByEchoedId(supportedTokens: List<SwapAsset>, echoedId: String): SwapAsset? =
        co.electriccoin.zcash.ui.common.model.near.resolveNearAsset(supportedTokens, echoedId)

    private data class Addresses(val deposit: SwapAddress, val destination: SwapAddress, val refund: SwapAddress)

    private suspend fun resolveAddresses(
        response: QuoteResponseDto,
        origin: SwapAsset,
        newFunding: Boolean,
    ): Addresses {
        val sdk = withTimeoutOrNull(WALLET_WAIT) { synchronizerProvider.getSynchronizer() }
            ?: throw IOException("Wallet unavailable for swap address validation")
        val deposit = response.quote.depositAddress
        val request = response.quoteRequest
        return if (origin.isZCashAsset) {
            val depositType = sdk.validateAddress(deposit)
            if (newFunding) {
                require(depositType != AddressType.Tex) {
                    "TEX swap deposits require an intermediate transparent wallet address and are not supported."
                }
            }
            Addresses(
                sdk.zcashAddress(deposit, depositType),
                DynamicSwapAddress(request.recipient),
                sdk.zcashAddress(request.refundTo),
            )
        } else {
            Addresses(
                DynamicSwapAddress(deposit),
                sdk.zcashAddress(request.recipient),
                DynamicSwapAddress(request.refundTo),
            )
        }
    }

    private suspend fun Synchronizer.zcashAddress(
        address: String,
        validated: AddressType? = null,
    ): ZcashSwapAddress =
        when (validated ?: validateAddress(address)) {
            AddressType.Unified -> if (!canReceiveMemo(address)) {
                ZcashTransparentSwapAddress(address)
            } else {
                ZcashShieldedSwapAddress(address)
            }
            AddressType.Shielded -> ZcashShieldedSwapAddress(address)

            AddressType.Tex,
            AddressType.Transparent -> ZcashTransparentSwapAddress(address)

            is AddressType.Invalid -> throw IllegalArgumentException("Zcash address is invalid")
        }
}

private fun QuoteResponseDto.requireExternalDeposit(origin: SwapAsset) {
    val network = origin.chainTicker.lowercase()
    val syntax = RecipientAddressPolicy.validate(quote.depositAddress, network)
    if (network == "zec" || syntax !is RecipientAddressPolicy.Validation.Valid) {
        throw SwapQuoteMismatchException.Rejected(
            type = SwapQuoteMismatchType.FUNDING_TERMS,
            message = "Invalid swap deposit address for the selected network"
        )
    }
}

// Only new funding is gated. Existing deposits must remain visible even when terms change.
private fun QuoteResponseDto.requireFundingTerms(request: QuoteRequest) {
    val echo = quoteRequest
    if (echo.amount.compareTo(request.amount) != 0) {
        throw SwapQuoteMismatchException.Rejected(
            type = SwapQuoteMismatchType.REQUESTED_AMOUNT,
            message = "Swap provider returned a different requested amount"
        )
    }
    val unsupportedDeposit = quote.depositMemo != null ||
        (echo.depositMode != null && echo.depositMode != "SIMPLE")
    // Older responses omit chain types. Reject a supplied value that changes a route.
    val changedRoute = echo.depositType?.let { it != request.depositType } == true ||
        echo.refundType?.let { it != request.refundType } == true ||
        echo.recipientType?.let { it != request.recipientType } == true
    val changedTerms = echo.dry != request.dry || echo.appFees != request.appFees
    if (unsupportedDeposit || changedRoute || changedTerms) {
        throw SwapQuoteMismatchException.Rejected(
            type = SwapQuoteMismatchType.FUNDING_TERMS,
            message = "Swap quote requires unsupported funding instructions or fees"
        )
    }
}

/** The only swap provider the app talks to; the id [NearSwapQuote] reports as its `provider`. */
internal const val NEAR_SWAP_PROVIDER = "near"

private val WALLET_WAIT = 2.minutes
private const val QUOTE_WAITING_TIME = 3000

// Extract only a positive integer in atomic units. Never render free-form service text.
private val bridgeMinimum =
    Regex("Amount is too low for bridge, try at least ([1-9][0-9]{0,77})", RegexOption.IGNORE_CASE)
