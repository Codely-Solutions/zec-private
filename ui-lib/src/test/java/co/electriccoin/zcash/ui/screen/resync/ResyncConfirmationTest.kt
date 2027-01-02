package co.electriccoin.zcash.ui.screen.resync

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmVM
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationVM
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class ResyncConfirmationTest {
    @Test
    fun leavingWhileAnotherWriteFinishesCannotAbandonAnAcceptedRewind() = runTest {
        val requested = BlockHeight.new(100)
        val tip = BlockHeight.new(102)
        for (actual in listOf(requested, tip)) {
            val router = mockk<NavigationRouter>(relaxed = true)
            val provider = mockk<SynchronizerProvider>(relaxed = true)
            val state = mockk<WalletRestoringStateProvider>(relaxed = true)
            val keep = mockk<IsKeepScreenOnDuringRestoreProvider>(relaxed = true)
            val engine = mockk<Synchronizer> {
                every { fullyScannedHeight } returns MutableStateFlow(tip)
                coEvery { rewindToNearestHeight(requested) } returns actual
            }
            coEvery { provider.getSynchronizer() } returns engine
            every { provider.isCurrentSynchronizer(engine) } returns true
            val access = WalletWriteAccess()
            val confirm = ConfirmResyncUseCase(provider, keep, state, router, access)
            val writer = launch { access.write<Unit>(access.token()) { awaitCancellation() } }
            runCurrent()
            val caller = launch { confirm(requested) }
            runCurrent()
            coVerify(exactly = 1) { engine.rewindToNearestHeight(requested) }
            verify(exactly = 0) { provider.resetSynchronizer() }
            caller.cancel()
            runCurrent()
            writer.cancelAndJoin()
            caller.join()
            verify(exactly = 1) { provider.resetSynchronizer() }
            val changes = if (actual == requested) 1 else 0
            coVerify(exactly = changes) { state.store(WalletRestoringState.RESYNCING) }
            coVerify(exactly = changes) { keep.clear() }
            verify(exactly = 0) { router.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC)) }
        }
    }

    @Test
    fun failedRewindLeavesStateAloneAndAValidNearestHeightAllowsRetry() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val engine = mockk<Synchronizer>()
        val provider = mockk<SynchronizerProvider>(relaxed = true)
        val state = mockk<WalletRestoringStateProvider>(relaxed = true)
        val keep = mockk<IsKeepScreenOnDuringRestoreProvider>(relaxed = true)
        val requested = BlockHeight.new(2500000L)
        coEvery { provider.getSynchronizer() } returns engine
        val scanned = MutableStateFlow<BlockHeight?>(null)
        every { engine.fullyScannedHeight } returns scanned
        every { provider.isCurrentSynchronizer(engine) } returns true
        coEvery { engine.rewindToNearestHeight(requested) } returns null
        val access = WalletWriteAccess()
        val confirm = ConfirmResyncUseCase(provider, keep, state, router, access)
        assertFailsWith<IllegalStateException> { confirm(requested) }
        scanned.value = requested
        assertFailsWith<IllegalStateException> { confirm(requested) }
        coVerify(exactly = 0) { engine.rewindToNearestHeight(any()) }
        val tip = BlockHeight.new(2500010L)
        scanned.value = tip
        assertFailsWith<IllegalStateException> { confirm(requested) }
        verify(exactly = 0) { provider.resetSynchronizer() }
        coEvery { engine.rewindToNearestHeight(requested) } returns tip
        assertFalse(confirm(requested))
        verify(exactly = 1) { provider.resetSynchronizer() }
        every { provider.isCurrentSynchronizer(engine) } returns false
        coEvery { engine.rewindToNearestHeight(requested) } returns BlockHeight.new(2500002L)
        assertFailsWith<IllegalStateException> { confirm(requested) }
        every { provider.isCurrentSynchronizer(engine) } returns true
        // The SDK can rewind some blocks but stop above the requested height.
        assertFalse(confirm(requested))
        coVerify(exactly = 0) { state.store(any()) }
        coVerify(exactly = 0) { keep.clear() }
        verify(exactly = 0) { router.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC)) }
        verify(exactly = 2) { provider.resetSynchronizer() }

        for (actual in listOf(requested, BlockHeight.new(2499999L))) {
            coEvery { engine.rewindToNearestHeight(requested) } returns actual
            assertTrue(confirm(requested))
        }
        coVerify(exactly = 2) { state.store(WalletRestoringState.RESYNCING) }
        coVerify(exactly = 2) { keep.clear() }
        verify(exactly = 4) { provider.resetSynchronizer() }
        every { provider.isAwaitingReplacement(engine) } returns true
        assertFailsWith<IllegalStateException> { confirm(requested) }
        every { provider.isAwaitingReplacement(engine) } returns false
        access.beginReset()
        assertFailsWith<IllegalStateException> { confirm(requested) }
        verify(exactly = 4) { provider.resetSynchronizer() }
        coVerify(exactly = 2) { state.store(any()) }
        verify(exactly = 2) { router.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC)) }
    }

    @Test
    fun repeatedTapsAndBackCannotInterruptARewind() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val router = mockk<NavigationRouter>(relaxed = true)
        val rewind = mockk<ConfirmResyncUseCase>()
        coEvery { rewind(any()) } coAnswers { awaitCancellation() }
        val date = mockk<GetResyncDataFromHeightUseCase>()
        coEvery { date(any()) } returns YearMonth.of(2025, 1)
        val wallet = mockk<PersistableWalletProvider>()
        coEvery { wallet.requirePersistableWallet() } returns mockk {
            every { birthday } returns BlockHeight.new(2500000L)
        }
        val stored = ResyncConfirmVM(wallet, router, rewind, date, mockk())
        val manual = ResyncHeightVM(router, rewind, mockk())
        val estimate = ResyncEstimationVM(
            ResyncEstimationArgs("fixture", 2500000L), router, mockk(),
            date, rewind, mockk()
        )
        try {
            val input = assertNotNull(manual.state.value.content).blockHeight
            input.onValueChange(NumberTextFieldInnerState.fromAmount(2500000.toBigDecimal()))
            val entered = assertNotNull(manual.state.first { it.content?.primaryButton?.isEnabled == true }.content)
            val estimated = assertNotNull(estimate.state.first { it.content != null }.content)
            kotlin.test.assertEquals(
                co.electriccoin.zcash.ui.design.util.stringRes("2500000"), estimated.blockHeightText
            )
            val initial = assertNotNull(stored.state.first { it.content != null }.content)
            for (action in listOf(entered.primaryButton, estimated.primaryButton, initial.confirm)) {
                action.onClick()
                runCurrent()
                action.onClick()
                runCurrent()
            }
            input.onValueChange(NumberTextFieldInnerState.fromAmount(2600000.toBigDecimal()))
            val busy = assertNotNull(manual.state.first { it.content?.primaryButton?.isLoading == true }.content)
            kotlin.test.assertFalse(busy.blockHeight.isEnabled)
            kotlin.test.assertEquals(entered.blockHeight.innerState, busy.blockHeight.innerState)
            initial.change.onClick()
            initial.onBack()
            entered.onBack()
            estimated.onBack()
            verify(exactly = 0) { router.back() }
            verify(exactly = 0) { router.forward(any()) }
            coVerify(exactly = 3) { rewind(any()) }
        } finally {
            listOf(stored, manual, estimate).forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
            Dispatchers.resetMain()
        }
    }
}
