package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.stampWalletSync
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import java.time.Instant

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
        assertSame(synchronizer, restarted.await()?.engine)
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
        assertSame(synchronizer, waiting.await()?.engine)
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
        val observed = checkNotNull(awaiting.await())
        assertSame(synchronizer, observed.engine)
        sync.value = mockk()

        val wallet = WalletWriteAccess()
        val timestamps = mockk<LastNetworkActivityStorageProvider>()
        val recorded = timestamps.stampWalletSync(wallet, wallet.token(), observed.time) {
            observed.engine === sync.value
        }
        assertFalse(recorded)
        coVerify(exactly = 0) { timestamps.stamp(any(), any()) }
    }

    @Test
    fun activityStampQueuedBehindAWalletWriteRejectsReset() = runTest {
        val wallet = WalletWriteAccess()
        val generation = wallet.token()
        val release = CompletableDeferred<Unit>()
        val busy = async { wallet.write(generation) { release.await() } }
        runCurrent()

        val timestamps = mockk<LastNetworkActivityStorageProvider>()
        val record = async { timestamps.stampWalletSync(wallet, generation, Instant.EPOCH) { true } }
        val reset = async { wallet.beginReset() }
        runCurrent()
        release.complete(Unit)
        busy.await()
        assertFalse(record.await())
        reset.await()
        coVerify(exactly = 0) { timestamps.stamp(any(), any()) }
    }
}
