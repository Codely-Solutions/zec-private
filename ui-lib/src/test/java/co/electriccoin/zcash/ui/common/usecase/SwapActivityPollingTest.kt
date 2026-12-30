package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SwapActivityPollingTest {
    private val account = AccountUuid.new(ByteArray(16))

    @Test
    fun visibleSwapRecoversAfterResetWithoutReusingTheRetiredOwner() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        var attempts = 0
        val requests = mutableListOf<Int>()
        val approved = account
        val terminal = mockk<SwapQuoteStatus> {
            every { status } returns SwapStatus.SUCCESS
            every { originAsset } returns SwapAssetTestFixture.asset()
            every { destinationAsset } returns SwapAssetTestFixture.zecAsset()
        }
        val completed = SwapQuoteStatusData(status = terminal, isLoading = false)
        backgroundScope.launch {
            polling.start(account, 0, "deposit") {
                refreshVisibleSwap(account, { true }, resolve@{
                    val attempt = ++attempts
                    if (attempt == 1) return@resolve null
                    if (attempt == 2) throw kotlinx.coroutines.CancellationException("SDK restarting")
                    TrackedSwap(
                        saved = mockk { every { needsBackgroundRefresh } returns true },
                        account = mockk { every { sdkAccount.accountUuid } returns approved },
                        version = 0L,
                    ) { attempt != 3 || requests.isEmpty() }
                }) {
                    requests += attempts
                    completed
                }
            }
        }
        advanceTimeBy(100_000)
        assertEquals(listOf(3, 4), requests)
        assertEquals(4, attempts)
    }

    @Test
    fun stalledOwnerLookupReleasesTheQueueAndCannotRetryForAChangedAccount() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        var selected = true
        var attempts = 0
        val calls = mutableListOf<Long>()
        backgroundScope.launch {
            polling.start(account, 0, "waiting", { selected }) {
                refreshVisibleSwap(account, { selected }, {
                    attempts++
                    kotlinx.coroutines.awaitCancellation()
                }) { error("Missing owner") }
            }
        }
        backgroundScope.launch {
            polling.start(account, 0, "ready") { calls += testScheduler.currentTime; false }
        }
        advanceTimeBy(17_000)
        assertEquals(listOf(16_000L), calls)
        selected = false
        advanceTimeBy(60_000)
        assertEquals(1, attempts)
    }

    @Test
    fun repeatedDisplayDuringLookupKeepsOneRetryAndRetiresOnSwitch() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        val release = CompletableDeferred<Unit>()
        var calls = 0
        fun show() = backgroundScope.launch {
            polling.start(account, 0, "deposit") {
                calls++
                release.await()
                true
            }
        }
        show()
        runCurrent()
        repeat(10) { show() }
        release.complete(Unit)
        advanceTimeBy(15_000)
        assertEquals(1, calls)
        advanceTimeBy(2_000)
        assertEquals(2, calls)
        polling.retireOthers { null }
        advanceTimeBy(60_000)
        assertEquals(2, calls)
    }

    @Test
    fun delayedSelectionNotificationKeepsTheNewlyDisplayedAccount() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        var selected: AccountUuid? = null
        val notification = { polling.retireOthers { selected } }
        val calls = mutableListOf<String>()
        selected = account
        backgroundScope.launch { polling.start(account, 1, "current") { calls += "current"; false } }
        runCurrent()
        notification()
        runCurrent()
        assertEquals(listOf("current"), calls)
    }

    @Test
    fun lastVisibleRowStopsRequestsAndReturningStartsOneFreshLookup() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        var calls = 0
        fun show() = backgroundScope.launch {
            polling.start(account, 0, "deposit") { calls++; true }
        }
        val home = show()
        val history = show()
        runCurrent()
        home.cancel()
        advanceTimeBy(17_000)
        assertEquals(2, calls)
        history.cancel()
        advanceTimeBy(120_000)
        assertEquals(2, calls)
        show()
        runCurrent()
        assertEquals(3, calls)
    }

    @Test
    fun removingTheFirstRowCannotSkipTheSharedRequestInterval() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        val calls = mutableListOf<Long>()
        fun show(deposit: String) = backgroundScope.launch {
            polling.start(account, 0, deposit) {
                calls += testScheduler.currentTime
                true
            }
        }
        val first = show("first")
        show("queued")
        advanceTimeBy(100)
        first.cancel()
        advanceTimeBy(900)
        assertEquals(listOf(0L), calls)
        runCurrent()
        assertEquals(listOf(0L, 1_000L), calls)
    }

    @Test
    fun accountChangeCancelsInFlightAndQueuedRequests() = runTest {
        val polling = SwapActivityPolling(backgroundScope)
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        for (deposit in listOf("first", "queued")) {
            backgroundScope.launch {
                polling.start(account, 0, deposit) {
                    calls += deposit
                    release.await()
                    true
                }
            }
        }
        runCurrent()
        polling.retireOthers { null }
        release.complete(Unit)
        backgroundScope.launch {
            polling.start(account, 1, "first") {
                calls += "replacement"
                false
            }
        }
        advanceTimeBy(60_000)
        assertEquals(listOf("first", "replacement"), calls)
    }
}
