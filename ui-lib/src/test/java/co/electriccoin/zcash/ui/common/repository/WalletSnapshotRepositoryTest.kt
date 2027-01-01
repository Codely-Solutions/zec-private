package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class WalletSnapshotRepositoryTest {
    private val tip = MutableStateFlow<BlockHeight?>(null)
    private val scanned = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
    private val statusFlow = MutableStateFlow(Synchronizer.Status.SYNCED)
    private val fresh = MutableStateFlow(true)
    private val engine = mockk<Synchronizer> {
        every { isChainTipFresh } returns fresh
        every { networkHeight } returns tip
        every { fullyScannedHeight } returns scanned
        every { status } returns statusFlow
    }
    private val engines = MutableStateFlow<Synchronizer?>(engine)
    private val provider = mockk<SynchronizerProvider> {
        every { synchronizer } returns engines
        every { isCurrentSynchronizer(engine) } returns true
        every { isAwaitingReplacement(engine) } returns false
    }
    private val state = MutableStateFlow(WalletRestoringState.RESTORING)
    private val storage = mockk<WalletRestoringStateProvider> {
        every { observe() } returns state
        coEvery { get() } answers { state.value }
        coEvery { store(any()) } answers { state.value = firstArg() }
    }
    private val access = WalletWriteAccess()
    private val repository = WalletSnapshotRepositoryImpl(provider, storage, access)

    @Test
    fun failedCompletionWriteDoesNotStopLaterSyncUpdates() = runTest {
        var attempts = 0
        coEvery { storage.store(any()) } answers {
            if (++attempts == 1) throw IOException()
            state.value = firstArg()
        }
        tip.value = scanned.value
        backgroundScope.launch { repository.observeCompletion() }
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(WalletRestoringState.RESTORING, state.value)
        tip.value = BlockHeight.new(101)
        runCurrent()
        scanned.value = tip.value
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(WalletRestoringState.SYNCING, state.value)
    }

    @Test
    fun restoreRequiresBothHeightsAndCanFinishWithoutAnotherStatusEvent() = runTest {
        backgroundScope.launch { repository.observeCompletion() }
        runCurrent()
        assertEquals(WalletRestoringState.RESTORING, state.value)
        tip.value = BlockHeight.new(101)
        runCurrent()
        assertEquals(WalletRestoringState.RESTORING, state.value)
        scanned.value = tip.value
        runCurrent()
        assertEquals(WalletRestoringState.SYNCING, state.value)
        coVerify(exactly = 1) { storage.store(any()) }
    }

    @Test
    fun savedHeightsCannotCompleteRestoreUntilFreshEvenAfterWaitingForStorage() = runTest {
        tip.value = scanned.value
        fresh.value = false
        backgroundScope.launch { repository.observeCompletion() }
        runCurrent()
        coVerify(exactly = 0) { storage.get() }
        coEvery { storage.get() } answers {
            fresh.value = false
            state.value
        }
        fresh.value = true
        runCurrent()
        coVerify(exactly = 1) { storage.get() }
        coVerify(exactly = 0) { storage.store(any()) }
        coEvery { storage.get() } answers { state.value }
        fresh.value = true
        runCurrent()
        assertEquals(WalletRestoringState.SYNCING, state.value)
        coVerify(exactly = 1) { storage.store(any()) }
    }

    @Test
    fun oldTipCannotFinishRescanBeforeReplacementCatchesUp() = runTest {
        tip.value = scanned.value
        state.value = WalletRestoringState.RESYNCING
        every { provider.isAwaitingReplacement(engine) } returns true
        backgroundScope.launch { repository.observeCompletion() }
        runCurrent()
        assertEquals(WalletRestoringState.RESYNCING, state.value)

        val progress = MutableStateFlow<BlockHeight?>(BlockHeight.new(80))
        val replacement = mockk<Synchronizer> {
            every { isChainTipFresh } returns fresh
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns progress
            every { status } returns statusFlow
        }
        every { provider.isCurrentSynchronizer(replacement) } returns true
        every { provider.isAwaitingReplacement(replacement) } returns false
        engines.value = replacement
        runCurrent()
        coVerify(exactly = 0) { storage.store(any()) }
        progress.value = tip.value
        runCurrent()
        assertEquals(WalletRestoringState.SYNCING, state.value)
        coVerify(exactly = 1) { storage.store(any()) }
    }

    @Test
    fun retiredEngineAndPendingResetCannotEndANewRestore() = runTest {
        every { provider.isCurrentSynchronizer(engine) } returns false
        tip.value = scanned.value
        state.value = WalletRestoringState.RESYNCING
        backgroundScope.launch { repository.observeCompletion() }
        runCurrent()
        coVerify(exactly = 0) { storage.store(any()) }
        access.beginReset()
        every { provider.isCurrentSynchronizer(engine) } returns true
        state.value = WalletRestoringState.RESTORING
        runCurrent()
        coVerify(exactly = 0) { storage.store(any()) }
    }
}
