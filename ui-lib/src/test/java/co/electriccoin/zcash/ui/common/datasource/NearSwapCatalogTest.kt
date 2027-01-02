package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchException
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import co.electriccoin.zcash.ui.common.model.near.NearTokenDto
import co.electriccoin.zcash.ui.common.model.near.NearSwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.near.QuoteRequest
import co.electriccoin.zcash.ui.common.model.near.QuoteResponseDto
import co.electriccoin.zcash.ui.common.model.near.SwapStatusResponseDto
import co.electriccoin.zcash.ui.common.model.near.SwapType
import co.electriccoin.zcash.ui.common.model.resolveSelection
import co.electriccoin.zcash.ui.common.provider.NearApiProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.common.model.near.SwapStatus as ProviderSwapStatus

class NearSwapCatalogTest {
    private val catalog = SwapCatalogTestFixture.assets
    private val zec = SwapCatalogTestFixture.nativeZec
    private val externalAssets = SwapCatalogTestFixture.externalAssets
    private val bitcoin = externalAssets.single { it.assetId == "nep141:btc.omft.near" }
    private val omni = bitcoin.copy(assetId = "1cs_v1:btc:native:coin", tokenTicker = "BTC(OMNI)")
    private val nearApiProvider = mockk<NearApiProvider>()
    private val synchronizer = mockk<Synchronizer>()
    private val synchronizerProvider = mockk<SynchronizerProvider>()
    private val dataSource = NearSwapDataSource(
        nearApiProvider,
        SwapCatalogTestFixture.tokenIcons,
        SwapCatalogTestFixture.tokenNames,
        SwapCatalogTestFixture.blockchains,
        synchronizerProvider
    )

    init {
        coEvery { synchronizerProvider.getSynchronizer() } returns synchronizer
        coEvery { synchronizer.validateAddress(ZEC_DEPOSIT) } returns AddressType.Shielded
        coEvery { synchronizer.validateAddress(ZEC_RECIPIENT) } returns AddressType.Shielded
        coEvery { synchronizer.validateAddress(ZEC_REFUND) } returns AddressType.Shielded
    }

    @Test
    fun conflictingIdsAreRemovedBeforeDeduplicationEvenWhenTheConflictHasNoPrice() = runBlocking {
        val btc = NearTokenDto(bitcoin.assetId, 8, "btc", "BTC", BigDecimal.ONE)
        val native = NearTokenDto(zec.assetId, 8, "zec", "ZEC", BigDecimal.ONE)
        val other = btc.copy(assetId = omni.assetId, symbol = "BTC(OMNI)")
        val rows = listOf(
            btc, native, other, other.copy(price = null),
            btc.copy(contractAddress = "other"), native.copy(decimals = 6, price = null)
        )
        for (order in listOf(rows, rows.reversed())) {
            coEvery { nearApiProvider.getSupportedTokens() } returns order
            assertEquals(listOf(omni.assetId), dataSource.getSupportedTokens().map { it.assetId })
        }
    }

    @Test
    fun equivalentProviderRowsKeepOneSelectablePricedAsset() = runBlocking {
        val btc = NearTokenDto(bitcoin.assetId, 8, "btc", "BTC", BigDecimal.ONE)
        val alias = btc.copy(symbol = "btc")
        val missing = alias.copy(price = null)
        for (rows in listOf(listOf(btc, alias), listOf(missing, btc), listOf(btc, missing))) {
            coEvery { nearApiProvider.getSupportedTokens() } returns rows
            val assets = dataSource.getSupportedTokens()
            val selected = assets.single()
            assertEquals(BigDecimal.ONE, selected.usdPrice)
            assertEquals(selected, assets.resolveSelection(selected))
        }
    }

    @Test
    fun laterPricedAliasCannotDisplaceAnotherDepositIdentity() = runBlocking {
        val btc = NearTokenDto(bitcoin.assetId, 8, "btc", "BTC", BigDecimal.ONE)
        val other = btc.copy(assetId = "test:other", symbol = "btc", price = null, contractAddress = "other")
        val alias = other.copy(symbol = "BTC", price = BigDecimal.ONE)
        coEvery { nearApiProvider.getSupportedTokens() } returns listOf(other, btc, alias)
        val assets = dataSource.getSupportedTokens()
        assertEquals(listOf(other.assetId, btc.assetId), assets.map { it.assetId })
        val selected = assets.single { it.usdPrice != null }
        assertEquals(btc.assetId, assets.resolveSelection(selected)?.assetId)
        val supported = assets.map { assertIs<NearSwapAsset>(it) } + zec
        assertSuccessfulStatus(Route(supported[1], zec, SwapType.FLEX_INPUT), listOf(supported))
    }

    @Test
    fun aDifferentTokensAliasCannotHideAnExistingDepositFromStatus() = runBlocking {
        val btc = NearTokenDto(bitcoin.assetId, 8, "btc", "BTC", BigDecimal.ONE)
        val other = btc.copy(assetId = "test:other", symbol = "btc", contractAddress = "other")
        coEvery { nearApiProvider.getSupportedTokens() } returns listOf(other, other.copy(symbol = "BTC"), btc)
        val assets = dataSource.getSupportedTokens().map { assertIs<NearSwapAsset>(it) }
        assertEquals(other.assetId, assets.single { it.usdPrice != null }.assetId)
        val hidden = assets.single { it.assetId == btc.assetId }
        assertEquals(null, hidden.usdPrice)
        assertSuccessfulStatus(Route(hidden, zec, SwapType.FLEX_INPUT), listOf(assets + zec))
    }

    @Test
    fun invalidZecPricesAreUnavailableWithoutLosingTheToken() = runBlocking {
        for (price in listOf(BigDecimal("0.00"), BigDecimal("-1"))) {
            val invalid = NearTokenDto(zec.assetId, zec.decimals, "zec", "ZEC", price)
            coEvery { nearApiProvider.getSupportedTokens() } returns listOf(invalid)
            val mapped = dataSource.getSupportedTokens().single()
            assertEquals(zec.assetId, mapped.assetId)
            assertEquals(null, mapped.usdPrice)
        }
    }

    @Test
    fun catalogDecoderAndMapperPreserveEverySupportedIdentityWithExtraProviderEntries() = runBlocking {
        val frozen = checkNotNull(javaClass.getResourceAsStream("/swap-catalog.json"))
            .bufferedReader().use { it.readText() }
        val entries = Json.decodeFromString<List<NearTokenDto>>(frozen)
        val btc = entries.single { it.assetId == bitcoin.assetId }
        val extra = listOf(
            btc.copy(assetId = omni.assetId, symbol = "BTC(OMNI)"),
            btc.copy(assetId = "test:other-token", symbol = "OTHER"),
        )
        for (order in listOf(entries + extra, (entries + extra).reversed())) {
            coEvery { nearApiProvider.getSupportedTokens() } returns order
            val mapped = dataSource.getSupportedTokens()
            for (asset in catalog) {
                val selected = mapped.single { it.assetId == asset.assetId }
                assertEquals(asset.copy(usdPrice = null), selected, asset.assetId)
            }
            assertEquals(omni.assetId, mapped.single { it.tokenTicker == "BTC(OMNI)" }.assetId)
        }
    }

    @Test
    fun quoteRequestsPreserveCatalogIdentityAndNormalizeTheFixedSide() =
        runBlocking {
            for (asset in externalAssets) {
                assertQuoteRequest(Route(asset, zec, SwapType.FLEX_INPUT), SwapMode.FLEX_INPUT)
                assertQuoteRequest(Route(zec, asset, SwapType.EXACT_INPUT), SwapMode.EXACT_INPUT)
                assertQuoteRequest(Route(zec, asset, SwapType.EXACT_OUTPUT), SwapMode.EXACT_OUTPUT)
            }
        }

    @Test
    fun successfulStatusesPreserveAmountsAndAssetIdentityInEitherCatalogOrder() =
        runBlocking {
            val statusCatalog = catalog + omni
            val orders = listOf(statusCatalog, statusCatalog.reversed())
            for (asset in externalAssets + omni) {
                assertSuccessfulStatus(Route(asset, zec, SwapType.FLEX_INPUT), orders)
                assertSuccessfulStatus(Route(zec, asset, SwapType.EXACT_INPUT), orders)
            }
        }

    @Test
    fun outgoingStatusesMapEachProviderState() =
        runBlocking {
            val route = Route(zec, bitcoin, SwapType.EXACT_INPUT)
            val cases = mapOf(
                ProviderSwapStatus.KNOWN_DEPOSIT_TX to SwapStatus.PENDING,
                ProviderSwapStatus.PENDING_DEPOSIT to SwapStatus.PENDING,
                ProviderSwapStatus.INCOMPLETE_DEPOSIT to SwapStatus.INCOMPLETE_DEPOSIT,
                ProviderSwapStatus.PROCESSING to SwapStatus.PROCESSING,
                ProviderSwapStatus.SUCCESS to SwapStatus.SUCCESS,
                ProviderSwapStatus.REFUNDED to SwapStatus.REFUNDED,
                ProviderSwapStatus.FAILED to SwapStatus.FAILED,
                ProviderSwapStatus.EXPIRED to SwapStatus.EXPIRED
            )
            assertEquals(ProviderSwapStatus.entries.toSet(), cases.keys)
            for ((providerStatus, expectedStatus) in cases) {
                coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns statusResponse(route, providerStatus)
                val result = dataSource.checkSwapStatus(route.deposit, catalog)
                assertEquals(expectedStatus, result.status, "${route.label}, $providerStatus")
                assertEquals(SwapMode.EXACT_INPUT, result.mode, route.label)
            }
        }

    @Test
    fun statusRejectsMissingOrDuplicateAssetIdentities() =
        runBlocking {
            // Use a non-aliased asset so the Bitcoin legacy identity cannot replace the missing entry.
            val asset = externalAssets.single { it.assetId == "nep141:eth.omft.near" }
            for (route in listOf(Route(asset, zec, SwapType.FLEX_INPUT), Route(zec, asset, SwapType.EXACT_OUTPUT))) {
                coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns
                    statusResponse(route, ProviderSwapStatus.PENDING_DEPOSIT)
                for (supported in listOf(catalog - asset, catalog + asset.copy())) {
                    val exception = assertFailsWith<AssetNotFoundException>(route.label) {
                        dataSource.checkSwapStatus(route.deposit, supported)
                    }
                    assertTrue(exception.message.orEmpty().contains(asset.assetId), route.label)
                }
            }
        }

    @Test
    fun newQuotesRejectUnsupportedFundingTermsBeforeShowingAnAddress() = runBlocking {
        val incoming = Route(bitcoin, zec, SwapType.FLEX_INPUT)
        val outgoing = Route(zec, bitcoin, SwapType.EXACT_OUTPUT)
        for ((route, mode) in listOf(incoming to SwapMode.FLEX_INPUT, outgoing to SwapMode.EXACT_OUTPUT)) {
            val base = quoteJson(route)
            val incompatible = listOf(
                base.replace("\"quote\": {", "\"quote\": {\"depositMemo\":\"synthetic-tag\","),
                base.replace("\"dry\": false", "\"dry\": true"),
                base.replace("\"appFees\": []", """"appFees": [{"recipient":"synthetic","fee":5}]"""),
            ) + listOf(
                """"depositMode":"MEMO"""",
                """"depositMode":"NEW_MODE"""",
                """"depositType":"INTENTS"""",
                """"refundType":"OTHER"""",
                """"recipientType":"INTENTS"""",
            ).map { base.replace("\"quoteRequest\": {", "\"quoteRequest\": {$it,") }
            for (raw in incompatible) {
                coEvery { nearApiProvider.requestQuote(any()) } returns Json.decodeFromString<QuoteResponseDto>(raw)
                val rejected = assertFailsWith<SwapQuoteMismatchException.Rejected> { requestQuote(route, mode) }
                assertEquals(SwapQuoteMismatchType.FUNDING_TERMS, rejected.type)
                assertTrue("synthetic-tag" !in rejected.message.orEmpty())
            }
        }
    }

    @Test
    fun floatingOutputCannotPromiseMoreThanTheQuoteOrUsePartialUnits() = runBlocking {
        val incoming = Route(bitcoin, zec, SwapType.FLEX_INPUT)
        val outgoing = Route(zec, bitcoin, SwapType.EXACT_INPUT)
        for ((route, mode) in listOf(incoming to SwapMode.FLEX_INPUT, outgoing to SwapMode.EXACT_INPUT)) {
            val response = Json.decodeFromString<QuoteResponseDto>(quoteJson(route))
            val quote = response.quote
            val invalid = listOf(
                quote.copy(minAmountOut = quote.amountOut + BigDecimal.ONE),
                quote.copy(minAmountOut = quote.amountOut - BigDecimal("0.5")),
                quote.copy(
                    amountOut = BigDecimal.ZERO,
                    amountOutFormatted = BigDecimal.ZERO,
                    minAmountOut = BigDecimal.ZERO,
                ),
            )
            for (terms in invalid) {
                coEvery { nearApiProvider.requestQuote(any()) } returns response.copy(quote = terms)
                val error = assertFailsWith<SwapQuoteMismatchException.Rejected> { requestQuote(route, mode) }
                assertEquals(SwapQuoteMismatchType.OUTPUT_AMOUNT, error.type)
            }
        }
    }

    @Test
    fun newFundingRequiresTheSameRequestedAtomicAmountAcrossModes() = runBlocking {
        val routes = listOf(
            Route(bitcoin, zec, SwapType.FLEX_INPUT) to SwapMode.FLEX_INPUT,
            Route(zec, bitcoin, SwapType.EXACT_INPUT) to SwapMode.EXACT_INPUT,
            Route(zec, bitcoin, SwapType.EXACT_OUTPUT) to SwapMode.EXACT_OUTPUT,
        )
        for ((route, mode) in routes) {
            val status = statusResponse(route, ProviderSwapStatus.INCOMPLETE_DEPOSIT)
            val original = status.quoteResponse
            val request = original.quoteRequest
            val equal = original.copy(quoteRequest = request.copy(amount = request.amount.setScale(2)))
            coEvery { nearApiProvider.requestQuote(any()) } returns equal
            assertEquals(mode, requestQuote(route, mode).mode)
            val changed = original.copy(quoteRequest = request.copy(amount = request.amount + BigDecimal.ONE))
            coEvery { nearApiProvider.requestQuote(any()) } returns changed
            val error = assertFailsWith<SwapQuoteMismatchException.Rejected> { requestQuote(route, mode) }
            assertEquals(SwapQuoteMismatchType.REQUESTED_AMOUNT, error.type)
            coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns status.copy(quoteResponse = changed)
            assertEquals(SwapStatus.INCOMPLETE_DEPOSIT, dataSource.checkSwapStatus(route.deposit, catalog).status)
        }
    }

    @Test
    fun malformedMinimumBlocksNewFundingButKeepsExistingHistoryReadable() = runBlocking {
        val route = Route(bitcoin, zec, SwapType.FLEX_INPUT)
        val status = statusResponse(route, ProviderSwapStatus.INCOMPLETE_DEPOSIT)
        val original = status.quoteResponse
        for (minimum in listOf(BigDecimal.ZERO, BigDecimal("0.5"), original.quote.amountIn + BigDecimal.ONE)) {
            val invalid = original.copy(quote = original.quote.copy(minAmountIn = minimum))
            coEvery { nearApiProvider.requestQuote(any()) } returns invalid
            val rejected = assertFailsWith<SwapQuoteMismatchException.Rejected> {
                requestQuote(route, SwapMode.FLEX_INPUT)
            }
            assertEquals(SwapQuoteMismatchType.FUNDING_TERMS, rejected.type)
            coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns status.copy(quoteResponse = invalid)
            val report = dataSource.checkSwapStatus(route.deposit, catalog)
            assertEquals(SwapStatus.INCOMPLETE_DEPOSIT, report.status)
            assertEquals(null, report.minimumAmountIn)
        }
    }

    @Test
    fun rejectWrongNetworkAndPaymentInstructionsBeforeShowingAnExternalDeposit() = runBlocking {
        val route = Route(bitcoin, zec, SwapType.FLEX_INPUT)
        val valid = Json.decodeFromString<QuoteResponseDto>(quoteJson(route))
        for (invalid in listOf("", " ${route.deposit}", "bitcoin:${route.deposit}?amount=9",
            SwapCatalogTestFixture.address("ltc"), route.deposit.dropLast(1))) {
            val response = valid.copy(quote = valid.quote.copy(depositAddress = invalid))
            coEvery { nearApiProvider.requestQuote(any()) } returns response
            val failure = assertFailsWith<SwapQuoteMismatchException> { requestQuote(route, SwapMode.FLEX_INPUT) }
            assertEquals(SwapQuoteMismatchType.FUNDING_TERMS, failure.type)
            assertEquals(null, failure.depositAddress)
        }
        val old = statusResponse(route, ProviderSwapStatus.PROCESSING)
        val historical = valid.copy(quote = valid.quote.copy(depositAddress = "old-deposit"))
        coEvery { nearApiProvider.checkSwapStatus("old-deposit") } returns old.copy(quoteResponse = historical)
        assertEquals(SwapStatus.PROCESSING, dataSource.checkSwapStatus("old-deposit", catalog).status)
    }

    @Test
    fun plainDepositRemainsAvailableAndStatusDoesNotAuthorizeNewFunding() = runBlocking {
        val route = Route(bitcoin, zec, SwapType.FLEX_INPUT)
        val simple = quoteJson(route).replace("\"quoteRequest\": {", "\"quoteRequest\": {\"depositMode\":\"SIMPLE\",")
        coEvery { nearApiProvider.requestQuote(any()) } returns Json.decodeFromString<QuoteResponseDto>(simple)
        assertEquals(route.deposit, requestQuote(route, SwapMode.FLEX_INPUT).depositAddress.address)
        val status = statusResponse(route, ProviderSwapStatus.PROCESSING)
        val response = status.quoteResponse
        coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns status.copy(
            quoteResponse = response.copy(quote = response.quote.copy(depositMemo = "synthetic-tag"))
        )
        assertEquals(SwapStatus.PROCESSING, dataSource.checkSwapStatus(route.deposit, catalog).status)
    }

    @Test
    fun quoteRejectsAnEchoWithADifferentAssetIdentity() =
        runBlocking {
            val bridgedBitcoin = externalAssets.single { it.assetId == "nep141:nbtc.bridge.near" }
            val incoming = Route(bitcoin, zec, SwapType.FLEX_INPUT)
            val outgoing = Route(zec, bitcoin, SwapType.EXACT_OUTPUT)
            // Keep the BTC deposit valid so only the echoed asset changes.
            val changed = Json.decodeFromString<QuoteResponseDto>(quoteJson(incoming.copy(origin = bridgedBitcoin)))
            coEvery { nearApiProvider.requestQuote(any()) } returns
                changed.copy(quote = changed.quote.copy(depositAddress = incoming.deposit))
            val rejectedOrigin = assertFailsWith<SwapQuoteMismatchException.Rejected>(incoming.label) {
                requestQuote(incoming, SwapMode.FLEX_INPUT)
            }
            assertEquals(SwapQuoteMismatchType.ORIGIN_ASSET, rejectedOrigin.type, incoming.label)

            coEvery { nearApiProvider.requestQuote(any()) } returns
                Json.decodeFromString<QuoteResponseDto>(quoteJson(outgoing.copy(destination = bridgedBitcoin)))
            val rejectedDestination = assertFailsWith<SwapQuoteMismatchException.Rejected>(outgoing.label) {
                requestQuote(outgoing, SwapMode.EXACT_OUTPUT)
            }
            assertEquals(SwapQuoteMismatchType.DESTINATION_ASSET, rejectedDestination.type, outgoing.label)
        }

    private suspend fun assertSuccessfulStatus(route: Route, orders: List<List<NearSwapAsset>>) {
        val response = statusResponse(route, ProviderSwapStatus.SUCCESS)
        coEvery { nearApiProvider.checkSwapStatus(route.deposit) } returns response
        for ((order, supported) in orders.withIndex()) {
            val label = "${route.label}, catalog order $order"
            val result = assertIs<NearSwapQuoteStatus>(dataSource.checkSwapStatus(route.deposit, supported), label)
            assertEquals(SwapStatus.SUCCESS, result.status, label)
            assertEquals(route.origin, result.originAsset, label)
            assertEquals(route.destination, result.destinationAsset, label)
            assertEquals(route.originAmount.atomic, result.quote.amountIn, label)
            assertEquals(route.destinationAmount.atomic, result.quote.amountOut, label)
            assertEquals(route.originAmount.formatted, result.quote.amountInFormatted, label)
            assertEquals(route.destinationAmount.formatted, result.quotedAmountOut, label)
            assertEquals(route.originAmount.formatted, result.depositedAmountFormatted, label)
            assertEquals(route.originAmount.formatted, result.executedAmountIn, label)
            assertEquals(route.destinationAmount.afterExecution, result.executedAmountOut, label)
            assertEquals(route.destinationAmount.afterExecution, result.amountOutFormatted, label)
            assertEquals(route.deposit, result.depositAddress.address, label)
            assertEquals(route.recipient, result.destinationAddress.address, label)
            assertEquals(route.refund, result.refundAddress.address, label)
            if (route.outgoing) {
                assertIs<ZcashShieldedSwapAddress>(result.depositAddress, label)
                assertIs<DynamicSwapAddress>(result.destinationAddress, label)
                assertIs<ZcashShieldedSwapAddress>(result.refundAddress, label)
            } else {
                assertIs<DynamicSwapAddress>(result.depositAddress, label)
                assertIs<ZcashShieldedSwapAddress>(result.destinationAddress, label)
                assertIs<DynamicSwapAddress>(result.refundAddress, label)
            }
        }
    }

    private suspend fun assertQuoteRequest(route: Route, mode: SwapMode) {
        val request = slot<QuoteRequest>()
        coEvery { nearApiProvider.requestQuote(capture(request)) } returns
            Json.decodeFromString<QuoteResponseDto>(quoteJson(route))

        val quote = requestQuote(route, mode)

        assertEquals(route.type, request.captured.swapType, route.label)
        assertEquals(route.origin.assetId, request.captured.originAsset, route.label)
        assertEquals(route.destination.assetId, request.captured.destinationAsset, route.label)
        assertEquals(0, route.fixedAmount.atomic.compareTo(request.captured.amount), route.label)
        assertEquals(route.refund, request.captured.refundTo, route.label)
        assertEquals(route.recipient, request.captured.recipient, route.label)
        assertEquals(SLIPPAGE_BPS, request.captured.slippageTolerance, route.label)
        assertEquals(mode, quote.mode, route.label)
        assertEquals(route.origin, quote.originAsset, route.label)
        assertEquals(route.destination, quote.destinationAsset, route.label)
        assertEquals(route.originAmount.atomic, quote.amountIn, route.label)
        assertEquals(route.destinationAmount.atomic, quote.amountOut, route.label)
    }

    private suspend fun requestQuote(route: Route, mode: SwapMode) =
        dataSource.requestQuote(
            swapMode = mode,
            amount = ENTERED_AMOUNT,
            refundAddress = route.refund,
            originAsset = route.origin,
            destinationAddress = route.recipient,
            destinationAsset = route.destination,
            slippage = BigDecimal.ONE
        )

    private fun statusResponse(route: Route, status: ProviderSwapStatus): SwapStatusResponseDto {
        val details = if (status == ProviderSwapStatus.SUCCESS) {
            """
            ,"swapDetails": {
                "depositedAmount": "${route.originAmount.atomic}",
                "depositedAmountFormatted": "${route.originAmount.formatted.toPlainString()}",
                "amountIn": "${route.originAmount.atomic}",
                "amountOut": "${route.destinationAmount.executedAtomic}"
            }
            """.trimIndent()
        } else {
            ""
        }
        return Json.decodeFromString(
            """
            {
                "status": "${status.apiValue}",
                "updatedAt": "2026-11-20T00:00:00Z",
                "quoteResponse": ${quoteJson(route)}$details
            }
            """.trimIndent()
        )
    }

    private fun quoteJson(route: Route): String =
        """
        {
            "timestamp": "2026-11-20T00:00:00Z",
            "quoteRequest": {
                "dry": false,
                "swapType": "${route.type.apiValue}",
                "slippageTolerance": $SLIPPAGE_BPS,
                "originAsset": "${route.origin.assetId}",
                "destinationAsset": "${route.destination.assetId}",
                "amount": "${route.fixedAmount.atomic}",
                "refundTo": "${route.refund}",
                "recipient": "${route.recipient}",
                "deadline": "2026-11-21T00:00:00Z",
                "appFees": []
            },
            "quote": {
                "depositAddress": "${route.deposit}",
                "amountIn": "${route.originAmount.atomic}",
                "amountInFormatted": "${route.originAmount.formatted.toPlainString()}",
                "amountInUsd": "60",
                "minAmountIn": "${route.originAmount.atomic}",
                "amountOut": "${route.destinationAmount.atomic}",
                "amountOutFormatted": "${route.destinationAmount.formatted.toPlainString()}",
                "amountOutUsd": "59",
                "minAmountOut": "${route.destinationAmount.atomic}",
                "deadline": "2026-11-21T00:00:00Z"
            }
        }
        """.trimIndent()

    private data class Route(val origin: NearSwapAsset, val destination: NearSwapAsset, val type: SwapType) {
        val outgoing = type != SwapType.FLEX_INPUT
        val label = "${origin.assetId} to ${destination.assetId} ($type)"
        val deposit = if (outgoing) ZEC_DEPOSIT else SwapCatalogTestFixture.address(origin.chainTicker)
        val recipient = if (outgoing) "synthetic-external-recipient" else ZEC_RECIPIENT
        val refund = if (outgoing) ZEC_REFUND else "synthetic-external-refund"
        val originAmount =
            Amount(if (type == SwapType.EXACT_OUTPUT) COUNTER_AMOUNT else ENTERED_AMOUNT, origin.decimals)
        val destinationAmount =
            Amount(if (type == SwapType.EXACT_OUTPUT) ENTERED_AMOUNT else COUNTER_AMOUNT, destination.decimals)
        val fixedAmount = if (type == SwapType.EXACT_OUTPUT) destinationAmount else originAmount
    }

    private class Amount(value: BigDecimal, decimals: Int) {
        val formatted: BigDecimal = value.setScale(decimals, RoundingMode.DOWN)
        val atomic: BigDecimal = formatted.movePointRight(decimals)
        val executedAtomic: BigDecimal = atomic.add(BigDecimal.ONE)
        val afterExecution: BigDecimal = executedAtomic.movePointLeft(decimals)
    }

    private companion object {
        val ENTERED_AMOUNT = BigDecimal("1.1234567890123456789012349")
        val COUNTER_AMOUNT = BigDecimal("2.2345678901234567890123459")
        const val SLIPPAGE_BPS = 100
        const val ZEC_DEPOSIT = "synthetic-zec-deposit"
        const val ZEC_RECIPIENT = "synthetic-zec-recipient"
        const val ZEC_REFUND = "synthetic-zec-refund"
    }
}
