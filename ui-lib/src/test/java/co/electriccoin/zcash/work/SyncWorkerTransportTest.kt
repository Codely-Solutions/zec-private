package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.Synchronizer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SyncWorkerTransportTest {
    private val currentStatus = MutableStateFlow(Synchronizer.Status.SYNCING)
    private val synchronizer = mockk<Synchronizer> { every { status } returns currentStatus }

    @Test
    fun workerStartingWithSuspendedSdkReturnsWithoutCompletingSync() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(null)
        assertFalse(awaitBackgroundSync(sync, MutableStateFlow(true)))
    }

    @Test
    fun intentionalWithdrawalStopsRunningWorkerAndFreshProcessCanSync() = runTest {
        val suspended = MutableStateFlow(false)
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        val waiting = async { awaitBackgroundSync(sync, suspended) }
        runCurrent()
        assertFalse(waiting.isCompleted)

        suspended.value = true
        sync.value = null
        assertFalse(waiting.await())

        sync.value = synchronizer
        suspended.value = false
        val restarted = async { awaitBackgroundSync(sync, suspended) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.SYNCED
        assertTrue(restarted.await())
    }

    @Test
    fun initiallyTerminalReplayDoesNotCountAsNewSyncWork() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        for (terminal in listOf(Synchronizer.Status.SYNCED, Synchronizer.Status.DISCONNECTED)) {
            currentStatus.value = terminal
            assertFalse(awaitBackgroundSync(sync, MutableStateFlow(false)))
        }
    }

    @Test
    fun failedConnectionAfterObservedWorkStillCounts() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        currentStatus.value = Synchronizer.Status.INITIALIZING
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.DISCONNECTED
        assertTrue(waiting.await())
    }

    @Test
    fun stoppedEngineDoesNotCountAsAnObservedAttempt() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        currentStatus.value = Synchronizer.Status.STOPPED
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.DISCONNECTED
        assertFalse(waiting.await())
    }

    @Test
    fun newEngineDoesNotInheritThePreviousEnginesObservedWork() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        sync.value = mockk {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
        }
        assertFalse(waiting.await())
    }
}
