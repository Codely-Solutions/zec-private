package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionReadState
import co.electriccoin.zcash.ui.common.datasource.MetadataReadUnavailableException
import co.electriccoin.zcash.ui.common.datasource.SelectedAccountDisplay
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [GetReloadableSwapQuoteUseCase] wraps [GetSwapStatusUseCase.observe] into a [SwapData] that also
 * carries a [ReloadHandle]; calling `requestReload()` re-subscribes to the status flow, and identical
 * consecutive emissions are de-duplicated.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GetReloadableSwapQuoteUseCaseTest {
    private val depositAddress = "deposit"

    @Test
    fun wrapsSwapStatusIntoSwapData() =
        runTest {
            val statusData = SwapQuoteStatusData(isLoading = false)
            val getSwapStatus = mockk<GetSwapStatusUseCase> { every { observe(any()) } returns flowOf(statusData) }

            val result = GetReloadableSwapQuoteUseCase(getSwapStatus).observe(depositAddress).first()

            assertEquals(statusData, result.data)
            assertEquals(statusData.status, result.status)
            assertEquals(statusData.isLoading, result.isLoading)
            assertEquals(statusData.error, result.error)
            verify { getSwapStatus.observe(depositAddress) }
        }

    @Test
    fun requestReloadReSubscribesToTheStatusFlow() =
        runTest {
            val first = SwapQuoteStatusData(isLoading = true)
            val second = SwapQuoteStatusData(isLoading = false)
            val getSwapStatus =
                mockk<GetSwapStatusUseCase> {
                    every { observe(any()) } returnsMany listOf(flowOf(first), flowOf(second))
                }

            val useCase = GetReloadableSwapQuoteUseCase(getSwapStatus)
            val emissions = mutableListOf<SwapData>()
            val job = launch { useCase.observe(depositAddress).collect { emissions += it } }
            advanceUntilIdle()

            emissions.first().handle.requestReload()
            advanceUntilIdle()

            verify(exactly = 2) { getSwapStatus.observe(depositAddress) }
            assertEquals(listOf(first, second), emissions.map { it.data })
            job.cancelAndJoin()
        }

    @Test
    fun deduplicatesConsecutiveIdenticalEmissions() =
        runTest {
            val statusData = SwapQuoteStatusData(isLoading = false)
            val getSwapStatus =
                mockk<GetSwapStatusUseCase> { every { observe(any()) } returns flowOf(statusData, statusData) }

            val useCase = GetReloadableSwapQuoteUseCase(getSwapStatus)
            val emissions = mutableListOf<SwapData>()
            val job = launch { useCase.observe(depositAddress).collect { emissions += it } }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            job.cancelAndJoin()
        }

    @Test
    fun acceptedObservationReplacesOlderLiveFieldsWhileTheProviderHasNotResponded() = runTest {
        val earlier = TransactionSwapMetadata(
            depositAddress, "near", Zatoshi(0), BigDecimal.ZERO, Instant.EPOCH,
            SwapAssetTestFixture.simpleAsset(), SwapAssetTestFixture.zecSimpleAsset(), SwapMode.FLEX_INPUT,
            SwapStatus.PROCESSING, BigDecimal.ONE, ownerAccount = EditAccountFixtures.zodl(), walletWriteToken = 0,
            statusUpdatedAt = Instant.ofEpochSecond(1),
        )
        val live = mockk<SwapQuoteStatus>(relaxed = true)
        val refresh = MutableStateFlow(SwapQuoteStatusData(live, isLoading = false, savedMetadata = earlier))
        val accepted = MutableStateFlow(listOf(earlier))
        val getStatus = mockk<GetSwapStatusUseCase> { every { observe(depositAddress) } returns refresh }
        val metadata = mockk<MetadataRepository> { every { observeSwapMetadata() } returns accepted }
        val emissions = mutableListOf<SwapData>()
        backgroundScope.launch {
            GetReloadableSwapQuoteUseCase(getStatus, metadata).observe(depositAddress).collect { emissions += it }
        }
        runCurrent()
        assertEquals(live, emissions.last().status)

        val newer = earlier.copy(statusUpdatedAt = Instant.ofEpochSecond(2))
        accepted.value = listOf(newer.copy(ownerAccount = EditAccountFixtures.keystone()))
        runCurrent()
        assertEquals(earlier, emissions.last().savedMetadata)
        assertEquals(live, emissions.last().status)

        accepted.value = listOf(newer)
        runCurrent()
        assertEquals(newer, emissions.last().savedMetadata)
        assertNull(emissions.last().status)
    }

    @Test
    fun aSuccessfulLookupOfAnAbsentRecordClearsReadOnlyHistory() = runTest {
        val owner = EditAccountFixtures.zodl()
        val ownerKey = owner.sdkAccount.accountUuid.toStorageKeyId()
        val partial = TransactionSwapMetadata(
            depositAddress, "near", Zatoshi(0), BigDecimal.ZERO, Instant.EPOCH,
            SwapAssetTestFixture.simpleAsset(), SwapAssetTestFixture.zecSimpleAsset(), SwapMode.FLEX_INPUT,
            SwapStatus.PROCESSING, BigDecimal.ONE, ownerAccount = owner, walletWriteToken = 0,
        )
        val current = MutableStateFlow(
            SwapQuoteStatusData(isLoading = false, error = MetadataReadUnavailableException())
        )
        val status = mockk<GetSwapStatusUseCase> {
            every { observeForAccount(depositAddress, owner, any()) } returns current
        }
        val metadata = mockk<MetadataRepository> {
            every { observeSwapMetadata() } returns flowOf(listOf(partial))
        }
        val accounts = mockk<AccountDataSource> {
            every { selectedAccountDisplay } returns flowOf(
                SelectedAccountDisplay(AccountSelectionReadState.VERIFIED, owner)
            )
        }
        val observed = mutableListOf<SwapData>()
        backgroundScope.launch {
            GetReloadableSwapQuoteUseCase(status, metadata, accounts)
                .observe(depositAddress, ownerKey).collect { observed += it }
        }
        runCurrent()
        assertEquals(partial, observed.last().displayedMetadata)
        assertNull(observed.last().savedMetadata)

        current.value = SwapQuoteStatusData(isLoading = false, error = IllegalStateException("No record"))
        runCurrent()
        assertNull(observed.last().displayedMetadata)
        assertEquals("No record", observed.last().error?.message)
    }

    @Test
    fun restoredSwapWaitsForTheAccountReadAndRejectsAConfirmedMismatch() = runTest {
        val owner = EditAccountFixtures.zodl()
        val different = EditAccountFixtures.keystone(isSelected = true)
        val selected = MutableStateFlow(SelectedAccountDisplay.Checking)
        val accounts = mockk<AccountDataSource> { every { selectedAccountDisplay } returns selected }
        val ownerStatus = SwapQuoteStatusData(isLoading = false)
        val getStatus = mockk<GetSwapStatusUseCase> {
            every { observeForAccount(depositAddress, owner, any()) } returns flowOf(ownerStatus)
        }
        val observed = mutableListOf<SwapData>()
        backgroundScope.launch {
            GetReloadableSwapQuoteUseCase(getStatus, accountDataSource = accounts)
                .observe(depositAddress, owner.sdkAccount.accountUuid.toStorageKeyId())
                .collect { observed += it }
        }
        runCurrent()
        assertTrue(observed.last().isLoading)
        assertNull(observed.last().error)
        verify(exactly = 0) { getStatus.observeForAccount(any(), any(), any()) }

        selected.value = SelectedAccountDisplay(AccountSelectionReadState.VERIFIED, different)
        runCurrent()
        assertIs<ActivityDetailUnavailableException>(observed.last().error)
        verify(exactly = 0) { getStatus.observeForAccount(any(), any(), any()) }

        selected.value = SelectedAccountDisplay(AccountSelectionReadState.VERIFIED, owner)
        runCurrent()
        assertEquals(ownerStatus, observed.last().data)
        verify(exactly = 1) { getStatus.observeForAccount(depositAddress, owner, any()) }
    }
}
