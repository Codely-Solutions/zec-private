package co.electriccoin.zcash.ui.common.datasource

import android.os.SystemClock
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.RecipientAddressPolicy
import co.electriccoin.zcash.ui.common.model.SWAP_SLIPPAGE_RANGE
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
import co.electriccoin.zcash.ui.common.model.near.requireNearTokenDecimals
import co.electriccoin.zcash.ui.common.model.near.requireNoAffiliateFees
import co.electriccoin.zcash.ui.common.model.near.requireSimpleChainRouting
import co.electriccoin.zcash.ui.common.model.near.toExactNearQuoteAmountOrNull
import co.electriccoin.zcash.ui.common.model.near.toNearProviderDecimalOrNull
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.NearApiProvider
import co.electriccoin.zcash.ui.common.provider.ResponseWithNearErrorException
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.TokenIconProvider
import co.electriccoin.zcash.ui.common.provider.TokenNameProvider
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector.mayContainGiftCardSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class NearSwapDataSource(
    private val nearApiProvider: NearApiProvider,
    private val tokenIconProvider: TokenIconProvider,
    private val tokenNameProvider: TokenNameProvider,
    private val blockchainProvider: BlockchainProvider,
    private val synchronizerProvider: SynchronizerProvider,
) : SwapDataSource {

    internal var elapsedRealtime: () -> Long = SystemClock::elapsedRealtime

    override suspend fun getSupportedTokens(): List<SwapAsset> =
        withContext(Dispatchers.Default) {
            nearApiProvider
                .getSupportedTokens()
                .map { buildSwapAsset(it) }
        }

    private fun buildSwapAsset(dto: NearTokenDto): SwapAsset =
        NearSwapAsset(
            tokenTicker = dto.symbol,
            tokenName = tokenNameProvider.getName(dto.symbol),
            tokenIcon = tokenIconProvider.getIcon(dto.symbol),
            usdPrice = dto.price,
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
        require(slippage in SWAP_SLIPPAGE_RANGE) { "Slippage is outside the supported range" }
        if (mayContainGiftCardSecret(destinationAddress) || mayContainGiftCardSecret(refundAddress)) {
            throw GiftCardAddressNotAllowedException()
        }

        val decimals =
            when (swapMode) {
                SwapMode.EXACT_INPUT, SwapMode.FLEX_INPUT -> originAsset.decimals
                SwapMode.EXACT_OUTPUT -> destinationAsset.decimals
            }

        requireNearTokenDecimals(decimals)
        val normalizedAmount = when (swapMode) {
            SwapMode.EXACT_INPUT, SwapMode.FLEX_INPUT -> amount.movePointRight(decimals).setScale(0, RoundingMode.DOWN)
            SwapMode.EXACT_OUTPUT -> requireNotNull(amount.toExactNearQuoteAmountOrNull(decimals)) {
                "Quote amount must be a positive whole number of base units"
            }
        }

        val slippageToleranceBps = slippage.multiply(BigDecimal(100), MathContext.DECIMAL128).toInt()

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

        val requestStartedElapsed = elapsedRealtime()
        val response =
            try {
                nearApiProvider.requestQuote(request)
            } catch (e: ResponseWithNearErrorException) {
                when {
                    e.error.message.contains("Amount is too low for bridge, try at least", true) -> {
                        val errorAmount =
                            e.error.message
                                .substringAfterLast(' ')
                                .toNearProviderDecimalOrNull() ?: throw e
                        val errorAsset =
                            when (swapMode) {
                                SwapMode.FLEX_INPUT -> originAsset
                                SwapMode.EXACT_INPUT -> originAsset
                                SwapMode.EXACT_OUTPUT -> destinationAsset
                            }
                        throw QuoteLowAmountException(
                            asset = errorAsset,
                            amount = errorAmount,
                            amountFormatted = errorAmount.movePointLeft(errorAsset.decimals)
                        )
                    }

                    e.error.message.contains("No quotes found", true) -> {
                        throw QuoteLowAmountException(
                            asset = originAsset,
                            amount = null,
                            amountFormatted = null
                        )
                    }

                    else -> {
                        throw e
                    }
                }
            }

        return try {
            require(!response.quoteRequest.dry) { "A simulation response cannot authorize swap funding" }
            if (response.quoteRequest.swapType != request.swapType) {
                throw SwapQuoteMismatchException.Rejected(
                    type = SwapQuoteMismatchType.SWAP_TYPE,
                    message =
                        "Swap quote type mismatch: requested ${request.swapType} " +
                            "but server returned ${response.quoteRequest.swapType}"
                )
            }
            val depositType =
                if (originAsset.isZCashAsset) {
                    synchronizerProvider.getSynchronizer().validateAddress(response.quote.depositAddress)
                } else {
                    null
                }
            require(depositType != AddressType.Tex) {
                "TEX swap deposits require an intermediate transparent wallet address and are not supported."
            }
            response.requireSimpleChainRouting()
            response.requireNoAffiliateFees()
            val deposit = response.quote.depositAddress
            require(deposit.isNotEmpty() && deposit.all { it in '!'..'~' }) {
                "Swap quote deposit address must be a single address"
            }
            require(originAsset.isZCashAsset ||
                RecipientAddressPolicy.validate(deposit, originAsset.blockchain.chainTicker) is
                    RecipientAddressPolicy.Validation.Valid) {
                "Swap quote deposit address does not match the selected network"
            }
            NearSwapQuote(
                response = response,
                originAsset = originAsset,
                destinationAsset = destinationAsset,
                depositAddress = getDepositAddress(response, originAsset),
                destinationAddress = getDestinationAddress(response, originAsset),
                refundAddress = getRefundAddress(response, originAsset),
                expectedSlippageToleranceBps = slippageToleranceBps,
                fundingDeadlineElapsed = response.fundingDeadlineAt(requestStartedElapsed),
            ).also {
                if (response.quoteRequest.amount.compareTo(request.amount) != 0) {
                    throw SwapQuoteMismatchException.Rejected(
                        type = SwapQuoteMismatchType.REQUESTED_AMOUNT,
                        message = "Swap quote echoed a different requested amount",
                    )
                }
            }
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
        require(!response.quoteResponse.quoteRequest.dry) { "A simulation response cannot settle a swap" }
        val originAsset =
            findAssetByEchoedId(supportedTokens, response.quoteResponse.quoteRequest.originAsset)
                ?: throw AssetNotFoundException(response.quoteResponse.quoteRequest.originAsset)
        val destinationAsset =
            findAssetByEchoedId(supportedTokens, response.quoteResponse.quoteRequest.destinationAsset)
                ?: throw AssetNotFoundException(response.quoteResponse.quoteRequest.destinationAsset)
        return NearSwapQuoteStatus(
            response = response,
            origin = originAsset,
            destination = destinationAsset,
            depositAddress = getDepositAddress(response.quoteResponse, originAsset),
            destinationAddress = getDestinationAddress(response.quoteResponse, originAsset),
            refundAddress = getRefundAddress(response.quoteResponse, originAsset),
        )
    }

    private fun findAssetByEchoedId(supportedTokens: List<SwapAsset>, echoedId: String): SwapAsset? =
        co.electriccoin.zcash.ui.common.model.near.resolveNearAsset(supportedTokens, echoedId)

    private suspend fun getDepositAddress(response: QuoteResponseDto, originAsset: SwapAsset): SwapAddress {
        val address = response.quote.depositAddress
        return if (originAsset.isZCashAsset) getZcashSwapAddress(address) else DynamicSwapAddress(address)
    }

    private suspend fun getDestinationAddress(response: QuoteResponseDto, originAsset: SwapAsset): SwapAddress {
        val address = response.quoteRequest.recipient
        return if (originAsset.isZCashAsset) DynamicSwapAddress(address) else getZcashSwapAddress(address)
    }

    private suspend fun getRefundAddress(response: QuoteResponseDto, originAsset: SwapAsset): SwapAddress {
        val address = response.quoteRequest.refundTo
        return if (originAsset.isZCashAsset) getZcashSwapAddress(address) else DynamicSwapAddress(address)
    }

    private suspend fun getZcashSwapAddress(address: String): ZcashSwapAddress =
        when (synchronizerProvider.getSynchronizer().validateAddress(address)) {
            AddressType.Unified,
            AddressType.Shielded -> ZcashShieldedSwapAddress(address)

            AddressType.Tex,
            AddressType.Transparent -> ZcashTransparentSwapAddress(address)

            is AddressType.Invalid -> throw IllegalArgumentException("Zcash address is invalid")
        }
}


private fun QuoteResponseDto.fundingDeadlineAt(requestStarted: Long): Long {
    val providerTime = maxOf(timestamp, observedAtProvider ?: timestamp)
    // Start before the network request and reserve one second for HTTP Date precision.
    val budget = (quote.deadline - providerTime - 1.seconds).inWholeMilliseconds
    return requestStarted + budget.coerceIn(0, Long.MAX_VALUE - requestStarted)
}

/** The only swap provider the app talks to; the id [NearSwapQuote] reports as its `provider`. */
internal const val NEAR_SWAP_PROVIDER = "near"

private const val QUOTE_WAITING_TIME = 3000
