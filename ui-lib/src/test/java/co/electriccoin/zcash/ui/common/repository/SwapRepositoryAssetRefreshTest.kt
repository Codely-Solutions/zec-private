package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.AssetNotFoundException
import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.metadata.ApprovedSwapAsset
import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import co.electriccoin.zcash.ui.common.provider.SwapAssetCacheProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import java.math.BigDecimal
import io.mockk.every
import kotlin.test.assertIs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SwapRepositoryAssetRefreshTest {
    private val zec = SwapAssetTestFixture.zecAsset()
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")

    private fun incomingDeposit() = mockk<TransactionSwapMetadata> {
        every { provider } returns "near"
        every { approvedOutput } returns null
        every { approvedOrigin } returns null
        every { approvedDestination } returns null
        every { mode } returns SwapMode.FLEX_INPUT
        every { depositAddress } returns "deposit"
        every { origin } returns SwapAssetTestFixture.simpleAsset()
        every { destination } returns SwapAssetTestFixture.zecSimpleAsset()
    }

    @Test
    fun interruptedCatalogLookupWaitsForNextStatusRequest() = runTest {
        val status = mockk<SwapQuoteStatus> {
            every { originAsset } returns btc
            every { destinationAsset } returns zec
        }
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } throws CancellationException("client") andThen listOf(zec, btc)
            coEvery { checkSwapStatus("deposit", listOf(btc, zec)) } returns status
        }
        val cache = mockk<SwapAssetCacheProvider>(relaxed = true) {
            coEvery { get() } returns listOf(zec, SwapAssetTestFixture.asset("eth", "eth", usdPrice = null))
        }
        val repository = repository(source, cache)
        val metadata = incomingDeposit()

        assertFailsWith<SwapAssetsUnavailableException> { repository.checkSwapStatus(metadata) }
        coVerify(exactly = 1) { source.getSupportedTokens() }
        coVerify(exactly = 0) { source.checkSwapStatus(any(), any()) }
        assertFalse(repository.assets.value.isLoading)
        assertEquals(status, repository.checkSwapStatus(metadata))
    }

    @Test
    fun interruptedCacheOperationsDoNotDiscardLivePrices() = runTest {
        val cache = mockk<SwapAssetCacheProvider> {
            coEvery { get() } throws CancellationException("read") andThen emptyList()
            coEvery { store(any()) } throws CancellationException("write") andThen Unit
        }
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns listOf(zec, btc)
        }
        val repository = repository(source, cache)
        repository.requestRefreshAssetsOnce()
        assertEquals(zec, repository.assets.value.zecAsset)
        assertNull(repository.assets.value.error)
        coVerify(exactly = 1) { cache.get() }
        coVerify(exactly = 1) { source.getSupportedTokens() }
    }

    @Test
    fun existingDepositRecoversOnlyAfterNativeUnitsAreCorrected() = runTest {
        val invalid = SwapAssetTestFixture.asset("zec", "zec", decimals = 9)
        val cached = SwapAssetTestFixture.asset("zec", "zec", usdPrice = null, decimals = 9)
        val cache = mockk<SwapAssetCacheProvider>(relaxed = true) {
            coEvery { get() } returns listOf(cached, SwapAssetTestFixture.asset(usdPrice = null))
        }
        val status = mockk<SwapQuoteStatus> {
            every { originAsset } returns btc
            every { destinationAsset } returns zec
        }
        val live = CompletableDeferred<List<SwapAsset>>()
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } coAnswers { live.await() }
            coEvery { checkSwapStatus("deposit", listOf(btc, zec)) } returns status
        }
        val repository = repository(source, cache)
        val metadata = incomingDeposit()
        val loading = backgroundScope.async { repository.requestRefreshAssetsOnce() }
        runCurrent()
        assertNull(repository.assets.value.statusAssets(metadata))
        live.complete(listOf(invalid, btc))
        loading.await()
        assertFailsWith<SwapAssetsUnavailableException> { repository.checkSwapStatus(metadata) }
        coVerify(exactly = 0) { source.checkSwapStatus(any(), any()) }

        coEvery { source.getSupportedTokens() } returns listOf(zec, btc)
        assertEquals(status, repository.checkSwapStatus(metadata))
        assertNull(repository.assets.value.error)
        coVerify(exactly = 1) { source.checkSwapStatus(any(), any()) }
    }

    @Test
    fun statusRefreshUsesTheApprovedIdAndRejectsAnotherTokenWithTheSameLabel() = runTest {
        val hidden = (btc as NearSwapAsset).copy(assetId = "test:old", contractAddress = "old", usdPrice = null)
        val metadata = incomingDeposit()
        val approved = ApprovedSwapAsset(hidden.assetId, hidden.decimals, hidden.contractAddress)
        every { metadata.approvedOrigin } returns approved
        val report = mockk<SwapQuoteStatus> {
            every { originAsset } returns hidden
            every { destinationAsset } returns zec
        }
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns listOf(zec, btc, hidden)
            coEvery { checkSwapStatus("deposit", listOf(btc, hidden, zec)) } returns report
        }
        val repository = repository(source)
        repository.assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
        assertEquals(report, repository.checkSwapStatus(metadata))
        assertEquals(listOf(btc), repository.assets.value.data)
        for (changed in listOf(btc, hidden.copy(decimals = 6), hidden.copy(contractAddress = "new"))) {
            every { report.originAsset } returns changed
            assertFailsWith<IllegalArgumentException> { repository.checkSwapStatus(metadata) }
        }
        coVerify(exactly = 1) { source.getSupportedTokens() }
    }

    @Test
    fun missingProviderIdRefreshesLegacyLabelsOnceWithoutReplayingTheDepositLookup() = runTest {
        val alias = (zec as NearSwapAsset).copy(assetId = "test:new-zec")
        val report = mockk<SwapQuoteStatus> {
            every { originAsset } returns btc
            every { destinationAsset } returns alias
        }
        val stale = listOf(btc, zec)
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns listOf(btc, alias)
            coEvery { checkSwapStatus("deposit", stale) } throws AssetNotFoundException(alias.assetId)
            coEvery { checkSwapStatus("deposit", listOf(btc, alias)) } returns report
        }
        val repository = repository(source)
        val metadata = incomingDeposit()
        repository.assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
        assertFailsWith<AssetNotFoundException> { repository.checkSwapStatus(metadata) }
        coVerify(exactly = 1) { source.checkSwapStatus(any(), any()) }
        assertEquals(report, repository.checkSwapStatus(metadata))
        coEvery { source.checkSwapStatus(any(), any()) } throws AssetNotFoundException("unknown")
        assertFailsWith<AssetNotFoundException> { repository.checkSwapStatus(metadata) }
        coVerify(exactly = 1) { source.getSupportedTokens() }
    }

    @Test
    fun duplicateNativeIdsKeepReceiptsInBothDirectionsWithoutEnablingNewQuotes() = runTest {
        val alias = (zec as NearSwapAsset).copy(assetId = "test:other-zec", usdPrice = null)
        val tokens = listOf(btc, zec, alias)
        val report = mockk<SwapQuoteStatus> {
            every { originAsset } returns btc
            every { destinationAsset } returns zec
        }
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns tokens
            coEvery { checkSwapStatus("deposit", tokens) } returns report
        }
        val repository = repository(source)
        val metadata = incomingDeposit()
        val approved = ApprovedSwapAsset(zec.assetId, zec.decimals, zec.contractAddress)
        every { metadata.approvedDestination } returns approved
        assertEquals(report, repository.checkSwapStatus(metadata))
        val catalog = repository.assets.value
        assertNull(catalog.zecAsset)
        assertFalse(catalog.hasUsableLivePrices)
        assertEquals(tokens, catalog.statusAssets(incomingDeposit()))
        every { metadata.origin } returns SwapAssetTestFixture.zecSimpleAsset()
        every { metadata.destination } returns SwapAssetTestFixture.simpleAsset()
        every { metadata.approvedDestination } returns null
        val other = ApprovedSwapAsset(alias.assetId, alias.decimals, alias.contractAddress)
        every { metadata.approvedOrigin } returns other
        assertEquals(tokens, catalog.statusAssets(metadata))
    }

    @Test
    fun missingPricesBlockTradingButKeepExistingDepositsTrackable() = runTest {
        val unpriced = SwapAssetTestFixture.asset(usdPrice = BigDecimal("0.00"))
        val negative = SwapAssetTestFixture.asset("eth", "eth", usdPrice = BigDecimal("-1"))
        val status = mockk<SwapQuoteStatus> {
            every { originAsset } returns unpriced
            every { destinationAsset } returns zec
        }
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns listOf(zec, unpriced, negative)
            coEvery { checkSwapStatus("deposit", listOf(unpriced, negative, zec)) } returns status
        }
        val repository = repository(source)
        repository.assets.value = SwapAssetTestFixture.assetsData(data = emptyList())
        val metadata = incomingDeposit()
        assertEquals(status, repository.checkSwapStatus(metadata))
        assertEquals(emptyList(), repository.assets.value.data)
        assertIs<SwapAssetsUnavailableException>(repository.assets.value.error)
        assertEquals(status, repository.checkSwapStatus(metadata))
        coVerify(exactly = 1) { source.getSupportedTokens() }
    }

    @Test
    fun clearDuringSharedRefreshLetsOneShotCallerRetry() =
        runTest {
            var calls = 0
            val dataSource =
                mockk<SwapDataSource> {
                    coEvery { getSupportedTokens() } coAnswers {
                        if (calls++ == 0) awaitCancellation() else listOf(zec, btc)
                    }
                }
            val repository = repository(dataSource)

            repository.requestRefreshAssets()
            runCurrent()
            val oneShot = backgroundScope.async { repository.requestRefreshAssetsOnce() }
            runCurrent()

            repository.clear()
            runCurrent()
            oneShot.await()

            assertEquals(2, calls)
            assertEquals(listOf(btc), repository.assets.value.data)
            assertNull(repository.assets.value.error)
        }

    @Test
    fun clearBeforeRefreshDispatchLetsOneShotCallerRetry() =
        runTest {
            val dataSource = mockk<SwapDataSource> { coEvery { getSupportedTokens() } returns listOf(zec, btc) }
            val repository = repository(dataSource)
            val oneShot =
                async(start = CoroutineStart.UNDISPATCHED) {
                    repository.requestRefreshAssetsOnce()
                }

            repository.clear()
            runCurrent()
            oneShot.await()

            assertEquals(listOf(btc), repository.assets.value.data)
            assertNull(repository.assets.value.error)
        }

    @Test
    fun retryDuringPeriodicDelayRefreshesImmediately() =
        runTest {
            var calls = 0
            val dataSource =
                mockk<SwapDataSource> {
                    coEvery { getSupportedTokens() } answers {
                        if (calls++ == 0) error("offline") else listOf(zec, btc)
                    }
                }
            val repository = repository(dataSource)

            repository.requestRefreshAssets()
            runCurrent()
            assertEquals(1, calls)

            repository.requestRefreshAssets()
            runCurrent()

            assertEquals(2, calls)
            assertEquals(listOf(btc), repository.assets.value.data)
            assertNull(repository.assets.value.error)
        }

    @Test
    fun oneShotDuringPeriodicDelayKeepsPeriodicRefresh() =
        runTest {
            var calls = 0
            val dataSource =
                mockk<SwapDataSource> {
                    coEvery { getSupportedTokens() } answers {
                        calls++
                        listOf(zec, btc)
                    }
                }
            val repository = repository(dataSource)

            repository.requestRefreshAssets()
            runCurrent()
            repository.requestRefreshAssetsOnce()
            assertEquals(2, calls)

            advanceTimeBy(30_000)
            runCurrent()

            assertEquals(3, calls)
            repository.clear()
        }

    @Test
    fun screenRefreshesPricesEveryThirtySeconds() =
        runTest {
            var calls = 0
            val dataSource =
                mockk<SwapDataSource> {
                    coEvery { getSupportedTokens() } answers {
                        calls++
                        listOf(zec, btc)
                    }
                }
            val repository = repository(dataSource)

            repository.requestRefreshAssets()
            runCurrent()
            assertEquals(1, calls)

            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(2, calls)

            repository.clear()
        }

    @Test
    fun cachedMetadataIsReplacedByLivePrices() =
        runTest {
            val cachedBtc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc", usdPrice = null)
            val cachedZec = SwapAssetTestFixture.asset(tokenTicker = "zec", chainTicker = "zec", usdPrice = null)
            val liveAssets = CompletableDeferred<List<SwapAsset>>()
            val dataSource = mockk<SwapDataSource> { coEvery { getSupportedTokens() } coAnswers { liveAssets.await() } }
            val cache =
                mockk<SwapAssetCacheProvider>(relaxed = true) {
                    coEvery { get() } returns listOf(cachedZec, cachedBtc)
                }
            val repository = repository(dataSource, cache)

            repository.requestRefreshAssets()
            runCurrent()
            assertEquals(listOf(cachedBtc), repository.assets.value.data)
            assertEquals(cachedZec, repository.assets.value.zecAsset)
            assertEquals(true, repository.assets.value.isLoading)

            liveAssets.complete(listOf(zec, btc))
            runCurrent()

            assertEquals(listOf(btc), repository.assets.value.data)
            assertEquals(zec, repository.assets.value.zecAsset)
            assertFalse(repository.assets.value.isLoading)
            assertNull(repository.assets.value.error)
        }

    @Test
    fun successfulRefreshDoesNotCacheAssetsMissingLivePrices() =
        runTest {
            val unpriced =
                SwapAssetTestFixture.asset(
                    tokenTicker = "dash",
                    chainTicker = "dash",
                    usdPrice = null
                )
            val dataSource =
                mockk<SwapDataSource> {
                    coEvery { getSupportedTokens() } returns listOf(zec, btc, unpriced)
                }
            val cache = mockk<SwapAssetCacheProvider>(relaxed = true)
            val repository = repository(dataSource, cache)

            repository.requestRefreshAssetsOnce()

            coVerify(exactly = 1) { cache.store(listOf(zec, btc)) }
        }

    private fun TestScope.repository(
        dataSource: SwapDataSource,
        cache: SwapAssetCacheProvider = mockk(relaxed = true)
    ) = SwapRepositoryImpl(dataSource, cache).apply { scope = backgroundScope }
}
