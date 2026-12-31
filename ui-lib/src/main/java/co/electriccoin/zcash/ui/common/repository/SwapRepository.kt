package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.QuoteAdmission
import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import co.electriccoin.zcash.crash.android.GlobalCrashReporter
import co.electriccoin.zcash.ui.common.datasource.AssetNotFoundException
import co.electriccoin.zcash.ui.common.datasource.NEAR_SWAP_PROVIDER
import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.matchesSelection
import co.electriccoin.zcash.ui.common.model.resolveSelection
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchException
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.isSame
import co.electriccoin.zcash.ui.common.model.hasNativeZecUnits
import co.electriccoin.zcash.ui.common.model.isZCashAsset
import co.electriccoin.zcash.ui.common.model.near.requireMatchingAsset
import co.electriccoin.zcash.ui.common.model.near.requireQuoteMatchesUserAmount
import co.electriccoin.zcash.ui.common.model.swapQuoteMismatchSignal
import co.electriccoin.zcash.ui.common.provider.SwapAssetCacheProvider
import co.electriccoin.zcash.wallet.foundation.RequestGeneration
import co.electriccoin.zcash.wallet.foundation.RequestId
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

interface SwapQuotePublication {
    fun clearQuote()

    fun clearIfCurrent(expected: SwapQuoteData.Success): Boolean

    fun clearQuoteIfCurrent(expected: SwapQuoteData.Success): Boolean

    fun markReviewReady(result: SwapQuoteData): Boolean

    fun peekReview(): SwapQuoteData?

    fun consumeReview(expected: SwapQuoteData? = null): SwapQuoteData?

    fun isReviewCurrent(result: SwapQuoteData): Boolean
}

class IncomingOwner(val account: WalletAccount, val permits: () -> Boolean)

interface SwapRepository : SwapQuotePublication {
    val assets: StateFlow<SwapAssetsData>

    val quote: StateFlow<SwapQuoteData?>

    fun requestRefreshAssets()

    suspend fun requestRefreshAssetsOnce()

    fun requestExactInputQuote(
        amount: BigDecimal,
        address: String,
        refundAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal,
        permitsWallet: () -> Boolean = { true },
    )

    fun requestExactOutputQuote(
        amount: BigDecimal,
        address: String,
        refundAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal,
        permitsWallet: () -> Boolean = { true },
    )

    fun requestFlexInputIntoZec(
        amount: BigDecimal,
        refundAddress: String,
        destinationAddress: String,
        originAsset: SwapAsset,
        slippage: BigDecimal,
        owner: IncomingOwner? = null,
    )

    @Throws(ResponseException::class)
    suspend fun submitDepositTransaction(txId: String, transactionProposal: SwapTransactionProposal)

    @Throws(
        ResponseException::class,
        AssetNotFoundException::class,
        SwapAssetsUnavailableException::class,
        IllegalArgumentException::class
    )
    suspend fun checkSwapStatus(swapMetadata: TransactionSwapMetadata): SwapQuoteStatus

    fun clear()
}

// The SDK stops starting submissions five minutes before the provider deadline.
// Allow a further minute for local creation and handoff. External deposits do not use the SDK.
private val localFundingMargin = 6.minutes

internal val SwapQuote.fundingCutoff
    get() = if (mode == FLEX_INPUT) deadline else deadline - localFundingMargin

sealed interface SwapQuoteData {
    data class Success(
        val quote: SwapQuote,
        val incoming: IncomingOwner? = null,
    ) : SwapQuoteData {
        val publicationId: String = java.util.UUID.randomUUID().toString()
        private val fundingWindow = TimeSource.Monotonic.markNow()
        private val publishedAt = Clock.System.now()
        private val cutoff
            get() = quote.fundingCutoff
        private val duration by lazy { cutoff - publishedAt }

        private var expired = false

        @Synchronized
        internal fun canFund(): Boolean {
            expired = expired || Clock.System.now() >= cutoff || fundingWindow.elapsedNow() >= duration
            return !expired
        }
    }

    data class Error(
        val mode: SwapMode,
        /**
         * The failure that ended the quote request. A [SwapQuoteMismatchException.Reported] carries the
         * report context of a rejected quote and routes to the mismatch sheet; every other failure stays
         * on the generic quote-error path.
         */
        val exception: Exception
    ) : SwapQuoteData

    data object Loading : SwapQuoteData
}

data class SwapAssetsData(
    val data: List<SwapAsset>? = null,
    val zecAsset: SwapAsset? = null,
    val isLoading: Boolean = false,
    val error: Exception? = null,
    internal val statusOnly: List<SwapAsset> = emptyList(),
) {
    internal fun matchesDraft(rendered: SwapAssetsData, selected: SwapAsset?) =
        zecAsset == rendered.zecAsset && (selected == null || data?.resolveSelection(selected) == selected)

    internal fun pricedZecFor(selected: SwapAsset): SwapAsset? {
        val supported = data?.resolveSelection(selected)?.usdPrice?.signum() == 1
        return zecAsset?.takeIf { supported && it.hasNativeZecUnits && it.usdPrice?.signum() == 1 }
    }

    internal fun statusAssets(metadata: TransactionSwapMetadata): List<SwapAsset>? {
        if (data == null) return null
        val available = data + statusOnly + listOfNotNull(zecAsset)
        return available.takeIf {
            available.any { it.hasNativeZecUnits } && available.any {
                metadata.origin.isSame(it.tokenTicker, it.chainTicker) && metadata.approvedOrigin?.matches(it) != false
            } && available.any {
                metadata.destination.isSame(it.tokenTicker, it.chainTicker) &&
                    metadata.approvedDestination?.matches(it) != false
            }
        }
    }

    val hasUsableLivePrices: Boolean
        get() =
            data?.any { asset -> asset.usdPrice?.let { it > BigDecimal.ZERO } == true } == true &&
                zecAsset?.usdPrice?.let { it > BigDecimal.ZERO } == true
}

/** Thrown by [SwapRepository.checkSwapStatus] when the supported-asset list could not be loaded. */
class SwapAssetsUnavailableException : Exception("Swap assets are unavailable")

@Suppress("TooManyFunctions")
class SwapRepositoryImpl(
    private val swapDataSource: SwapDataSource,
    private val swapAssetCacheProvider: SwapAssetCacheProvider,
) : SwapRepository {
    /**
     * Scope the background refresh/quote jobs run on. A test seam: unit tests replace it with a
     * test dispatcher before invoking any method, so the fire-and-forget jobs run deterministically.
     */
    @set:RestrictTo(RestrictTo.Scope.TESTS)
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    override val assets = MutableStateFlow(SwapAssetsData())

    override val quote = MutableStateFlow<SwapQuoteData?>(null)

    private var lastMissingAssetRefresh: kotlin.time.TimeMark? = null
    private var refreshSession: AssetsRefreshSession? = null

    private var requestQuoteJob: Job? = null
    private var reviewPermitted: () -> Boolean = { true }

    private val quoteGeneration = RequestGeneration()
    private var readyReview: SwapQuoteData? = null
    private var consumedReview: SwapQuoteData? = null

    override fun requestRefreshAssets() {
        getOrStartRefreshAssetsSession(keepRefreshing = true)
    }

    override suspend fun requestRefreshAssetsOnce() {
        while (true) {
            val session = getOrStartRefreshAssetsSession(keepRefreshing = false)
            session.firstRefresh.join()
            if (!session.firstRefresh.isCancelled) return
        }
    }

    /**
     * Both public refresh entry points share this job. Besides avoiding duplicate catalog calls,
     * hydrating here ensures an on-demand refresh can expose cached metadata just like navigation.
     */
    private fun getOrStartRefreshAssetsSession(keepRefreshing: Boolean): AssetsRefreshSession =
        synchronized(this) {
            val activeSession = refreshSession?.takeIf { it.job?.isActive == true }
            if (activeSession != null && !activeSession.firstRefresh.isCompleted) {
                activeSession.keepRefreshing = activeSession.keepRefreshing || keepRefreshing
                return@synchronized activeSession
            }

            // A completed first refresh means the periodic job is sleeping. A user-driven refresh
            // must fetch immediately instead of waiting for the next 30-second tick.
            val shouldKeepRefreshing = keepRefreshing || activeSession?.keepRefreshing == true
            activeSession?.job?.cancel()

            AssetsRefreshSession(keepRefreshing = shouldKeepRefreshing).also { session ->
                refreshSession = session
                val job =
                    scope
                        .launch {
                            hydrateAssetsFromCache()
                            do {
                                refreshAssetsInternal()
                                session.firstRefresh.complete(Unit)
                                val continueRefreshing =
                                    synchronized(this@SwapRepositoryImpl) {
                                        if (refreshSession === session && session.keepRefreshing) {
                                            true
                                        } else {
                                            if (refreshSession === session) refreshSession = null
                                            false
                                        }
                                    }
                                if (!continueRefreshing) break
                                delay(ASSET_REFRESH_INTERVAL)
                            } while (true)
                        }.also { launchedJob ->
                            // launch may be cancelled before its body is dispatched, so cleanup cannot
                            // rely on a finally block inside the coroutine.
                            launchedJob.invokeOnCompletion {
                                if (!session.firstRefresh.isCompleted) session.firstRefresh.cancel()
                            }
                        }
                session.job = job
            }
        }

    private class AssetsRefreshSession(
        val firstRefresh: CompletableDeferred<Unit> = CompletableDeferred(),
        var keepRefreshing: Boolean,
        var job: Job? = null,
    )

    @Suppress("TooGenericExceptionCaught")
    private suspend fun refreshAssetsInternal() {
        assets.update { it.copy(isLoading = true, error = null) }
        try {
            val tokens = swapDataSource.getSupportedTokens()
            currentCoroutineContext().ensureActive()
            // Existing deposits still need their asset identities when market prices disappear.
            val (filtered, statusOnly) = tokens.filterNot(SwapAsset::isZCashAsset).partition {
                it.usdPrice?.signum() == 1
            }
            val zecAsset = tokens.singleOrNull(SwapAsset::isZCashAsset)?.takeIf { it.hasNativeZecUnits }
            // Ambiguous native IDs cannot fund a quote. A receipt can still resolve its exact ID.
            val nativeReceipts = tokens.filter { it !== zecAsset && it.hasNativeZecUnits }
            val live = SwapAssetsData(data = filtered, zecAsset = zecAsset, statusOnly = statusOnly + nativeReceipts)
            try {
                // Persist only assets that the live path can actually offer. Prices themselves are
                // stripped by the cache provider, but a cached selection will still exist in the
                // next live catalog instead of becoming a permanently disabled orphan.
                swapAssetCacheProvider.store(tokens.filter { it === zecAsset || it in filtered })
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                GlobalCrashReporter.reportCaughtException(e)
            }
            currentCoroutineContext().ensureActive()
            assets.value = if (live.hasUsableLivePrices) {
                live
            } else {
                live.copy(error = SwapAssetsUnavailableException())
            }
        } catch (_: CancellationException) {
            // Only a cancelled session should restart its waiters. Let the next poll retry a client failure.
            finishFailedRefresh(SwapAssetsUnavailableException())
        } catch (e: Exception) {
            finishFailedRefresh(e)
        }
    }

    private suspend fun finishFailedRefresh(failure: Exception) {
        currentCoroutineContext().ensureActive()
        assets.update { assets ->
            // Without prices the picker needs an error to offer Retry.
            assets.copy(isLoading = false, error = failure.takeUnless { assets.hasUsableLivePrices })
        }
    }

    private suspend fun hydrateAssetsFromCache() {
        if (assets.value.data != null) return
        val cachedAssets = try {
            swapAssetCacheProvider.get()
        } catch (_: CancellationException) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        if (cachedAssets.isEmpty()) return
        assets.update {
            it.copy(
                data = cachedAssets.filterNot(SwapAsset::isZCashAsset),
                zecAsset = cachedAssets.singleOrNull(SwapAsset::isZCashAsset)?.takeIf { it.hasNativeZecUnits },
                error = null,
                isLoading = true,
            )
        }
    }

    override fun requestExactInputQuote(
        amount: BigDecimal,
        address: String,
        refundAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal,
        permitsWallet: () -> Boolean,
    ) {
        requestSwapFromZecQuote(
            amount = amount,
            address = address,
            mode = EXACT_INPUT,
            refundAddress = refundAddress,
            destinationAsset = destinationAsset,
            slippage = slippage,
            permitsWallet = permitsWallet,
        )
    }

    override fun requestExactOutputQuote(
        amount: BigDecimal,
        address: String,
        refundAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal,
        permitsWallet: () -> Boolean,
    ) {
        requestSwapFromZecQuote(
            amount = amount,
            address = address,
            mode = EXACT_OUTPUT,
            refundAddress = refundAddress,
            destinationAsset = destinationAsset,
            slippage = slippage,
            permitsWallet = permitsWallet,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    override fun requestFlexInputIntoZec(
        amount: BigDecimal,
        refundAddress: String,
        destinationAddress: String,
        originAsset: SwapAsset,
        slippage: BigDecimal,
        owner: IncomingOwner?,
    ) {
        launchQuoteRequest(owner?.permits ?: { true }) { generation ->
            val destinationAsset = assets.value.pricedZecFor(originAsset)
            if (destinationAsset == null) {
                publishQuote(generation, SwapQuoteData.Error(FLEX_INPUT, SwapAssetsUnavailableException()))
                return@launchQuoteRequest
            }
            var receivedQuote: SwapQuote? = null
            try {
                currentCoroutineContext()[QuoteAdmission]?.requireCurrent()
                val result =
                    swapDataSource.requestQuote(
                        swapMode = FLEX_INPUT,
                        amount = amount,
                        refundAddress = refundAddress,
                        originAsset = originAsset,
                        destinationAddress = destinationAddress,
                        destinationAsset = destinationAsset,
                        slippage = slippage
                    )
                currentCoroutineContext().ensureActive()
                receivedQuote = result
                requireQuoteMatchesUserAmount(
                    quoted = result.amountInFormatted,
                    requested = amount,
                    decimals = result.originAsset.decimals
                )
                requireSupportedSelectedAsset(
                    name = "originAsset",
                    type = SwapQuoteMismatchType.ORIGIN_ASSET,
                    supportedAssets = assets.value.data,
                    selectedAsset = originAsset,
                    actual = result.originAsset
                )
                requireExpectedAsset(
                    name = "destinationAsset",
                    type = SwapQuoteMismatchType.DESTINATION_ASSET,
                    expected = destinationAsset,
                    actual = result.destinationAsset
                )
                requireMatchingAddress(
                    name = "refundAddress",
                    type = SwapQuoteMismatchType.REFUND_ADDRESS,
                    expected = refundAddress,
                    actual = result.refundAddress.address
                )
                requireMatchingAddress(
                    name = "destinationAddress",
                    type = SwapQuoteMismatchType.RECIPIENT_ADDRESS,
                    expected = destinationAddress,
                    actual = result.destinationAddress.address
                )
                publishQuote(generation, SwapQuoteData.Success(quote = result, incoming = owner))
            } catch (e: SwapQuoteMismatchException) {
                currentCoroutineContext().ensureActive()
                GlobalCrashReporter.reportCaughtException(swapQuoteMismatchSignal(e))
                publishQuote(
                    generation,
                    SwapQuoteData.Error(
                        mode = FLEX_INPUT,
                        exception = e.withQuoteReportContext(receivedQuote, originAsset, destinationAsset)
                    )
                )
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                publishQuote(generation, SwapQuoteData.Error(FLEX_INPUT, e))
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun requestSwapFromZecQuote(
        amount: BigDecimal,
        address: String,
        mode: SwapMode,
        refundAddress: String,
        destinationAsset: SwapAsset,
        slippage: BigDecimal,
        permitsWallet: () -> Boolean,
    ) {
        launchQuoteRequest(permitsWallet) { generation ->
            val originAsset = assets.value.pricedZecFor(destinationAsset)
            if (originAsset == null) {
                publishQuote(generation, SwapQuoteData.Error(mode, SwapAssetsUnavailableException()))
                return@launchQuoteRequest
            }
            var receivedQuote: SwapQuote? = null
            try {
                currentCoroutineContext()[QuoteAdmission]?.requireCurrent()
                val result =
                    swapDataSource.requestQuote(
                        swapMode = mode,
                        amount = amount,
                        refundAddress = refundAddress,
                        originAsset = originAsset,
                        destinationAddress = address,
                        destinationAsset = destinationAsset,
                        slippage = slippage
                    )
                currentCoroutineContext().ensureActive()
                receivedQuote = result
                when (mode) {
                    EXACT_INPUT,
                    FLEX_INPUT -> {
                        requireQuoteMatchesUserAmount(
                            quoted = result.amountInFormatted,
                            requested = amount,
                            decimals = result.originAsset.decimals
                        )
                    }

                    EXACT_OUTPUT -> {
                        requireQuoteMatchesUserAmount(
                            quoted = result.amountOutFormatted,
                            requested = amount,
                            decimals = result.destinationAsset.decimals
                        )
                    }
                }
                requireExpectedAsset(
                    name = "originAsset",
                    type = SwapQuoteMismatchType.ORIGIN_ASSET,
                    expected = originAsset,
                    actual = result.originAsset
                )
                requireSupportedSelectedAsset(
                    name = "destinationAsset",
                    type = SwapQuoteMismatchType.DESTINATION_ASSET,
                    supportedAssets = assets.value.data,
                    selectedAsset = destinationAsset,
                    actual = result.destinationAsset
                )
                requireMatchingAddress(
                    name = "destinationAddress",
                    type = SwapQuoteMismatchType.RECIPIENT_ADDRESS,
                    expected = address,
                    actual = result.destinationAddress.address
                )
                requireMatchingAddress(
                    name = "refundAddress",
                    type = SwapQuoteMismatchType.REFUND_ADDRESS,
                    expected = refundAddress,
                    actual = result.refundAddress.address
                )
                publishQuote(generation, SwapQuoteData.Success(quote = result))
            } catch (e: SwapQuoteMismatchException) {
                currentCoroutineContext().ensureActive()
                GlobalCrashReporter.reportCaughtException(swapQuoteMismatchSignal(e))
                publishQuote(
                    generation,
                    SwapQuoteData.Error(
                        mode = mode,
                        exception = e.withQuoteReportContext(receivedQuote, originAsset, destinationAsset)
                    )
                )
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                publishQuote(generation, SwapQuoteData.Error(mode, e))
            }
        }
    }

    override suspend fun submitDepositTransaction(txId: String, transactionProposal: SwapTransactionProposal) {
        swapDataSource.submitDepositTransaction(
            txHash = txId,
            depositAddress = transactionProposal.destination.address
        )
    }

    override suspend fun checkSwapStatus(swapMetadata: TransactionSwapMetadata): SwapQuoteStatus {
        val recovery = swapMetadata.requireNearRecovery()
        val cached = assets.value.statusAssets(swapMetadata)
        val result = try {
            swapDataSource.checkSwapStatus(
                depositAddress = recovery.reference,
                supportedTokens = cached ?: getSupportedTokensForStatus(swapMetadata)
            )
        } catch (missing: AssetNotFoundException) {
            // Older receipts record labels only. Repair the catalog for the next poll without replaying the request.
            if (cached != null && reserveMissingAssetRefresh()) requestRefreshAssetsOnce()
            throw missing
        }
        requireMatchingAsset(
            name = "origin",
            type = SwapQuoteMismatchType.ORIGIN_ASSET,
            expectedTokenTicker = swapMetadata.origin.tokenTicker,
            expectedChainTicker = swapMetadata.origin.chainTicker,
            actual = result.originAsset
        )
        requireMatchingAsset(
            name = "destination",
            type = SwapQuoteMismatchType.DESTINATION_ASSET,
            expectedTokenTicker = swapMetadata.destination.tokenTicker,
            expectedChainTicker = swapMetadata.destination.chainTicker,
            actual = result.destinationAsset
        )
        require(
            swapMetadata.approvedOrigin?.matches(result.originAsset) != false &&
                swapMetadata.approvedDestination?.matches(result.destinationAsset) != false
        ) {
            "Swap asset identity changed"
        }
        return swapMetadata.verifySettlement(result)
    }

    private fun reserveMissingAssetRefresh(): Boolean =
        synchronized(this) {
            if (lastMissingAssetRefresh?.elapsedNow()?.let { it < ASSET_REFRESH_INTERVAL } == true) {
                false
            } else {
                lastMissingAssetRefresh = TimeSource.Monotonic.markNow()
                true
            }
        }

    private suspend fun getSupportedTokensForStatus(metadata: TransactionSwapMetadata): List<SwapAsset> {
        // The picker cache can omit a deposit token. Refresh once before resolving provider IDs.
        requestRefreshAssetsOnce()
        val refreshed = assets.firstOrNull { !it.isLoading }
        refreshed?.statusAssets(metadata)?.let { return it }
        refreshed?.error?.let { throw it }
        throw SwapAssetsUnavailableException()
    }

    override fun clear() {
        synchronized(this) {
            refreshSession?.job?.cancel()
            refreshSession = null
        }
        assets.update {
            if (it.data == null) SwapAssetsData() else it.copy(isLoading = false, error = null)
        }
        clearQuote()
    }

    override fun clearIfCurrent(expected: SwapQuoteData.Success): Boolean = synchronized(this) {
        if (quote.value !== expected) return@synchronized false
        clear()
        true
    }

    override fun clearQuoteIfCurrent(expected: SwapQuoteData.Success): Boolean = synchronized(this) {
        if (quote.value !== expected) return@synchronized false
        clearQuote()
        true
    }

    /** Loading is visible before callers collect a result; old jobs cannot publish into a new request. */
    private fun launchQuoteRequest(permitsWallet: () -> Boolean, block: suspend (RequestId) -> Unit) {
        val job =
            synchronized(this) {
                val generation = quoteGeneration.advance()
                requestQuoteJob?.cancel()
                readyReview = null
                consumedReview = null
                quote.value = SwapQuoteData.Loading
                reviewPermitted = permitsWallet
                val admission = QuoteAdmission {
                    synchronized(this) { quoteGeneration.isCurrent(generation) } && permitsWallet()
                }
                scope.launch(admission, start = CoroutineStart.LAZY) { block(generation) }
                    .also { requestQuoteJob = it }
            }
        job.start()
    }

    private fun publishQuote(generation: RequestId, result: SwapQuoteData) {
        synchronized(this) {
            if (quoteGeneration.isCurrent(generation)) quote.value = result
        }
    }

    override fun markReviewReady(result: SwapQuoteData): Boolean = synchronized(this) {
        if (!isReviewCurrent(result) || result === consumedReview) return@synchronized false
        readyReview = result
        true
    }

    override fun peekReview(): SwapQuoteData? = synchronized(this) {
        readyReview?.takeIf(::isReviewCurrent)
    }

    override fun consumeReview(expected: SwapQuoteData?): SwapQuoteData? = synchronized(this) {
        val ready = readyReview
        if (ready == null || expected != null && ready !== expected) return@synchronized null
        readyReview = null
        if (!isReviewCurrent(ready)) return@synchronized null
        consumedReview = ready
        ready
    }

    override fun isReviewCurrent(result: SwapQuoteData): Boolean = synchronized(this) {
        if (quote.value !== result || result == SwapQuoteData.Loading || !reviewPermitted()) return@synchronized false
        if (result is SwapQuoteData.Success) {
            val quote = result.quote
            val selected = if (quote.mode == FLEX_INPUT) quote.originAsset else quote.destinationAsset
            val zec = if (quote.mode == FLEX_INPUT) quote.destinationAsset else quote.originAsset
            assets.value.pricedZecFor(selected)?.matchesSelection(zec) == true
        } else {
            true
        }
    }

    override fun clearQuote() {
        synchronized(this) {
            quoteGeneration.advance()
            requestQuoteJob?.cancel()
            requestQuoteJob = null
            reviewPermitted = { true }
            readyReview = null
            consumedReview = null
            quote.value = null
        }
    }
}

val DEFAULT_SLIPPAGE = BigDecimal("2")

private val ASSET_REFRESH_INTERVAL = 30.seconds

private fun requireExpectedAsset(
    name: String,
    type: SwapQuoteMismatchType,
    expected: SwapAsset,
    actual: SwapAsset
) {
    if (!actual.matchesSelection(expected)) {
        throw SwapQuoteMismatchException.Rejected(type, "Swap quote $name identity or units changed")
    }
}

/**
 * Looks the user-selected asset up in the currently-supported assets by id (requiring it to still be
 * supported) and matches the quote against that canonical record — catching a stale/unknown selection
 * and a selection whose ticker/chain disagrees with the supported record.
 *
 * A selection missing from the loaded list is a client-side staleness, not a request-vs-response
 * disagreement, so it stays a plain rejection; only the echo comparison reports a typed mismatch.
 */
private fun requireSupportedSelectedAsset(
    name: String,
    type: SwapQuoteMismatchType,
    supportedAssets: List<SwapAsset>?,
    selectedAsset: SwapAsset,
    actual: SwapAsset
) {
    val supported = supportedAssets?.resolveSelection(selectedAsset)
    requireNotNull(supported) {
        "Swap quote asset mismatch: $name=${selectedAsset.assetId} is not a currently-supported swap asset"
    }
    requireExpectedAsset(name, type, supported, actual)
}

private fun requireMatchingAddress(
    name: String,
    type: SwapQuoteMismatchType,
    expected: String,
    actual: String
) {
    if (expected != actual) {
        throw SwapQuoteMismatchException.Rejected(
            type = type,
            message = "Swap quote address mismatch: expected $name=$expected but quote returned $actual"
        )
    }
}

/**
 * The same rejection in its reported form, carrying what the mismatch report needs — the quote id support
 * can hand the swap provider, the provider itself and both assets of the request — attached as a new
 * immutable rejection, leaving the thrown one untouched. This is the only place a
 * [SwapQuoteMismatchException.Reported] is built, so every rejection the mismatch sheet sees has all
 * three non-null. The quote only exists once the data source returned it, and whatever the data source
 * already resolved wins; a rejection that never saw a quote is reported against the only provider the app
 * swaps with.
 */
private fun SwapQuoteMismatchException.withQuoteReportContext(
    receivedQuote: SwapQuote?,
    originAsset: SwapAsset,
    destinationAsset: SwapAsset
): SwapQuoteMismatchException.Reported =
    withReportContext(
        depositAddress = depositAddress ?: receivedQuote?.depositAddress?.address,
        provider = provider ?: receivedQuote?.provider ?: NEAR_SWAP_PROVIDER,
        originAsset = originAsset,
        destinationAsset = destinationAsset
    )
