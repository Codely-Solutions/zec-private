package co.electriccoin.zcash.ui.common.wallet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ExchangeRateTimerTest {
    @Test
    fun clockRollbackAllowsRetryWithoutAutoRefreshingAnInvalidRate() = runTest {
        val timestamp = flowOf(Clock.System.now() + 60.minutes)
        val refresh = timestamp.rateDeadlineReached(2.minutes)
        val stale = timestamp.rateDeadlineReached(15.minutes) { error("Unexpected automatic retry") }
        assertTrue(refresh.first())
        assertTrue(stale.first())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun removingTheRateCancelsItsPendingRefresh() = runTest {
        val timestamp = MutableStateFlow<Instant?>(Clock.System.now())
        val values = mutableListOf<Boolean>()
        val timer = timestamp.rateDeadlineReached(15.minutes) { error("Removed rate was refreshed") }
        val job = launch { timer.toList(values) }
        runCurrent()
        timestamp.value = null
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(false), values)
        job.cancelAndJoin()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun refreshesWhenCollectionResumesWithAnExpiredRate() =
        runTest {
            val timestamp = MutableStateFlow<Instant?>(Clock.System.now())
            var refreshes = 0
            val lock = timestamp.rateDeadlineReached(15.minutes) { refreshes++ }
            val foreground = launch { lock.collect {} }
            runCurrent()
            foreground.cancelAndJoin()

            // The flow was unobserved when the rate expired.
            timestamp.value = Clock.System.now() - 16.minutes
            assertTrue(lock.first())
            assertEquals(1, refreshes)
        }

    @Test
    fun refreshesOnceWhenTheRateExpiresDuringCollection() =
        runTest {
            var refreshes = 0
            val lock = flowOf(Clock.System.now() - 14.minutes).rateDeadlineReached(15.minutes) { refreshes++ }

            assertEquals(listOf(false, true), lock.toList())
            assertEquals(1, refreshes)
        }

    @Test
    fun doesNotRefreshWhenNoRateHasLoaded() =
        runTest {
            var refreshes = 0
            val lock = flowOf(null).rateDeadlineReached(15.minutes) { refreshes++ }

            assertEquals(listOf(false), lock.toList())
            assertEquals(0, refreshes)
        }
}
