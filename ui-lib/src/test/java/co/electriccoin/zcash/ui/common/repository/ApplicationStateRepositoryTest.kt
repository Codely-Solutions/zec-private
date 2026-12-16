package co.electriccoin.zcash.ui.common.repository

import androidx.lifecycle.Lifecycle
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProviderImpl
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ApplicationStateRepositoryTest {
    @Test
    fun foregroundReturnStillStartsProcessorRecoveryWithoutAnExtraRetry() = runTest {
        val foreground = MutableStateFlow(false)
        val calls = mutableListOf<String>()
        val engine = mockk<Synchronizer> {
            every { onForeground() } answers { calls += "foreground" }
            every { onBackground() } answers { calls += "background" }
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
            every { fullyScannedHeight } returns MutableStateFlow(null)
        }
        val provider = mockk<SynchronizerProvider> {
            every { isCurrentEngine(engine) } returns true
            every { currentEngineFailure } returns mockk()
        }
        val retries = mutableListOf<Boolean>()
        backgroundScope.launch {
            relaySynchronizerLifecycle(
                flowOf(engine), foreground, flowOf(false), flowOf(false), walletTransport = WalletTransportAccess()
            ) { _, retry ->
                retries += retry
                provider.canStartForeground(engine, retry)
            }
        }
        runCurrent()
        foreground.value = true
        advanceTimeBy(40_000)
        assertEquals(listOf(false, true), retries)
        assertEquals(listOf("background", "foreground"), calls)
    }

    @Test
    fun androidStopAndReturnRelayToTheSdkAndForegroundConsumers() = runTest {
        val application = ApplicationStateProviderImpl()
        val calls = mutableListOf<String>()
        val synchronizer = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { fullyScannedHeight } returns MutableStateFlow(null)
            every { onForeground() } answers { calls += "foreground" }
            every { onBackground() } answers { calls += "background" }
        }
        application.onApplicationLifecycleChanged(Lifecycle.Event.ON_START)
        backgroundScope.launch {
            relaySynchronizerLifecycle(
                flowOf(synchronizer), application.isInForeground, flowOf(false), flowOf(false),
                walletTransport = WalletTransportAccess(),
            )
        }
        val returns = mutableListOf<Unit>()
        backgroundScope.launch { application.observeOnForeground().collect { returns += Unit } }
        runCurrent()
        assertEquals(0, returns.size)

        application.onApplicationLifecycleChanged(Lifecycle.Event.ON_STOP)
        runCurrent()
        assertEquals(listOf("foreground", "background"), calls)

        application.onApplicationLifecycleChanged(Lifecycle.Event.ON_START)
        runCurrent()
        assertEquals(listOf("foreground", "background", "foreground"), calls)
        assertEquals(1, returns.size)
    }

    @Test
    fun foregroundStartWaitsForMigrationStateAndStopsWhenItIsBlocked() = runTest {
        val lifecycleCalls = mutableListOf<String>()
        val synchronizer = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { fullyScannedHeight } returns MutableStateFlow(null)
            every { onForeground() } answers { lifecycleCalls += "foreground" }
            every { onBackground() } answers { lifecycleCalls += "background" }
        }
        val current = MutableStateFlow<Synchronizer?>(synchronizer)
        val foreground = MutableStateFlow(true)
        val blocked = MutableStateFlow(true)
        val pending = MutableStateFlow(false)
        val suspended = MutableStateFlow(false)
        backgroundScope.launch {
            relaySynchronizerLifecycle(current, foreground, blocked, pending, suspended, WalletTransportAccess())
        }
        runCurrent()
        blocked.value = false
        runCurrent()
        blocked.value = true
        runCurrent()
        foreground.value = false
        runCurrent()
        blocked.value = false
        runCurrent()
        foreground.value = true
        runCurrent()

        assertEquals(listOf("background", "foreground", "background", "foreground"), lifecycleCalls)

        suspended.value = true
        runCurrent()
        assertEquals("background", lifecycleCalls.last())
        suspended.value = false
        runCurrent()
        assertEquals("foreground", lifecycleCalls.last())

        // Reset preparation can fail while the existing SDK is still loaded.
        pending.value = true
        runCurrent()
        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        assertEquals(
            listOf("background", "foreground", "background", "foreground", "background", "foreground", "background"),
            lifecycleCalls,
        )
    }

    @Test
    fun stalledStartupReassertsForegroundOnceAndOnlyForTheAdmittedEngine() = runTest {
        val state = MutableStateFlow(Synchronizer.Status.INITIALIZING)
        var starts = 0
        val engine = mockk<Synchronizer> {
            every { status } returns state
            every { fullyScannedHeight } returns MutableStateFlow(null)
            every { onForeground() } answers { starts += 1 }
            every { onBackground() } returns Unit
        }
        val selected = MutableStateFlow<Synchronizer?>(engine)
        val foreground = MutableStateFlow(true)
        val migration = MutableStateFlow(false)
        val reset = MutableStateFlow(false)
        val transport = MutableStateFlow(false)
        var admitted = true
        backgroundScope.launch {
            relaySynchronizerLifecycle(
                selected, foreground, migration, reset, transport, WalletTransportAccess()
            ) { _, _ ->
                admitted
            }
        }
        runCurrent()
        advanceTimeBy(20_000)
        state.value = Synchronizer.Status.SYNCING
        advanceTimeBy(29_999)
        assertEquals(1, starts)
        advanceTimeBy(120_000)
        assertEquals(2, starts)
        for (gate in listOf(migration, reset, transport)) {
            gate.value = true
            runCurrent()
            gate.value = false
            runCurrent()
            val before = starts
            advanceTimeBy(10_000)
            gate.value = true
            advanceTimeBy(40_000)
            assertEquals(before, starts)
            gate.value = false
            runCurrent()
        }
        foreground.value = false
        val stopped = starts
        advanceTimeBy(40_000)
        assertEquals(stopped, starts)
        foreground.value = true
        runCurrent()
        selected.value = null
        advanceTimeBy(40_000)
        assertEquals(stopped + 1, starts)
        selected.value = engine
        runCurrent()
        admitted = false
        advanceTimeBy(40_000)
        assertEquals(stopped + 2, starts)
        admitted = true
        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        state.value = Synchronizer.Status.SYNCED
        advanceTimeBy(40_000)
        assertEquals(stopped + 3, starts)
    }

    @Test
    fun committedEndpointChangeCancelsRecoveryBeforeTheCoordinatorPublishesItsReplacement() = runTest {
        val access = WalletTransportAccess()
        var starts = 0
        val previous = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
            every { fullyScannedHeight } returns MutableStateFlow(null)
            every { onForeground() } answers { starts += 1 }
            every { onBackground() } returns Unit
        }
        var replacementStarts = 0
        val replacement = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            every { fullyScannedHeight } returns MutableStateFlow(null)
            every { onForeground() } answers { replacementStarts += 1 }
        }
        val current = MutableStateFlow<Synchronizer?>(previous)
        val foreground = MutableStateFlow(true)
        backgroundScope.launch {
            relaySynchronizerLifecycle(
                current, foreground, flowOf(false), flowOf(false), walletTransport = access
            )
        }
        advanceTimeBy(29_000)
        assertEquals(1, starts)
        assertEquals(true, access.ifIdleSwitch {
            access.retire(previous)
            true
        })
        advanceTimeBy(40_000)
        assertEquals(1, starts)
        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        assertEquals(1, starts)
        current.value = replacement
        runCurrent()
        assertEquals(1, replacementStarts)
    }
}
