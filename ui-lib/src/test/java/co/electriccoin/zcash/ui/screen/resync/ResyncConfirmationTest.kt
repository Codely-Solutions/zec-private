package co.electriccoin.zcash.ui.screen.resync

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.IsKeepScreenOnDuringRestoreProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import kotlin.test.assertFailsWith
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationVM
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightVM
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmVM
import io.mockk.every
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class ResyncConfirmationTest {
    @Test
    fun failedRewindLeavesStateAloneAndAValidNearestHeightAllowsRetry() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val engine = mockk<Synchronizer>()
        val provider = mockk<SynchronizerProvider>(relaxed = true)
        val state = mockk<WalletRestoringStateProvider>(relaxed = true)
        val keep = mockk<IsKeepScreenOnDuringRestoreProvider>(relaxed = true)
        val requested = BlockHeight.new(2500000L)
        coEvery { provider.getSynchronizer() } returns engine
        coEvery { engine.rewindToNearestHeight(requested) } returns null
        val confirm = ConfirmResyncUseCase(provider, keep, state, router)
        assertFailsWith<IllegalStateException> { confirm(requested) }
        coVerify(exactly = 0) { state.store(any()) }
        coVerify(exactly = 0) { keep.clear() }
        verify(exactly = 0) { router.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC)) }
        verify(exactly = 0) { provider.resetSynchronizer() }

        coEvery { engine.rewindToNearestHeight(requested) } returns BlockHeight.new(2499999L)
        confirm(requested)
        coVerify { state.store(WalletRestoringState.RESYNCING) }
        coVerify { keep.clear() }
        verify { provider.resetSynchronizer() }
        verify { router.replaceAll(KeepOpenArgs(KeepOpenFlow.RESYNC)) }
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
            val initial = assertNotNull(stored.state.first { it.content != null }.content)
            for (action in listOf(entered.primaryButton, estimated.primaryButton, initial.confirm)) {
                action.onClick()
                runCurrent()
                action.onClick()
                runCurrent()
            }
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
