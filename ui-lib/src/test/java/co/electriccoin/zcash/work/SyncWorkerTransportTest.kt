package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class SyncWorkerTransportTest {
    private val currentStatus = MutableStateFlow(Synchronizer.Status.SYNCING)
    private val synchronizer = mockk<Synchronizer> { every { status } returns currentStatus }

    @Test
    fun workerStartingWithSuspendedSdkReturnsWithoutCompletingSync() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(null)
        assertNull(awaitBackgroundSync(sync, MutableStateFlow(true)))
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
        assertNull(waiting.await())

        sync.value = synchronizer
        suspended.value = false
        val restarted = async { awaitBackgroundSync(sync, suspended) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.SYNCED
        assertSame(synchronizer, restarted.await())
    }

    @Test
    fun initiallyTerminalReplayDoesNotCountAsNewSyncWork() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        for (terminal in listOf(Synchronizer.Status.SYNCED, Synchronizer.Status.DISCONNECTED)) {
            currentStatus.value = terminal
            assertNull(awaitBackgroundSync(sync, MutableStateFlow(false)))
        }
    }

    @Test
    fun failedConnectionAfterObservedWorkStillCounts() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        currentStatus.value = Synchronizer.Status.INITIALIZING
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.DISCONNECTED
        assertSame(synchronizer, waiting.await())
    }

    @Test
    fun stoppedEngineDoesNotCountAsAnObservedAttempt() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        currentStatus.value = Synchronizer.Status.STOPPED
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.DISCONNECTED
        assertNull(waiting.await())
    }

    @Test
    fun newEngineDoesNotInheritThePreviousEnginesObservedWork() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        val waiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        sync.value = mockk {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
        }
        assertNull(waiting.await())
    }

    @Test
    fun aCompletedOldEngineCannotStampAfterReplacement() = runTest {
        val sync = MutableStateFlow<Synchronizer?>(synchronizer)
        val awaiting = async { awaitBackgroundSync(sync, MutableStateFlow(false)) }
        runCurrent()
        currentStatus.value = Synchronizer.Status.SYNCED
        val observed = awaiting.await()
        assertSame(synchronizer, observed)
        sync.value = mockk()

        val wallet = WalletWriteAccess()
        var stamps = 0
        recordBackgroundSync(wallet, wallet.token(), { observed === sync.value }) { stamps += 1 }
        assertEquals(0, stamps)
    }

    @Test
    fun activityStampQueuedBehindAWalletWriteRejectsReset() = runTest {
        val wallet = WalletWriteAccess()
        val generation = wallet.token()
        val release = CompletableDeferred<Unit>()
        val busy = async { wallet.write(generation) { release.await() } }
        runCurrent()

        var stamps = 0
        val record = async { recordBackgroundSync(wallet, generation, { true }) { stamps += 1 } }
        val reset = async { wallet.beginReset() }
        runCurrent()
        release.complete(Unit)
        busy.await()
        record.await()
        reset.await()
        assertEquals(0, stamps)
    }
}
