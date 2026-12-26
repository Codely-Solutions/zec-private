package co.electriccoin.zcash.ui.screen.resync

import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationVM
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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
    fun repeatedTapsAndBackCannotInterruptARewind() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val router = mockk<NavigationRouter>(relaxed = true)
        val rewind = mockk<ConfirmResyncUseCase> { coEvery { invoke(any()) } coAnswers { awaitCancellation() } }
        val manual = ResyncHeightVM(router, rewind, mockk())
        val estimate = ResyncEstimationVM(
            ResyncEstimationArgs("fixture", 2500000L), router, mockk(),
            mockk { coEvery { invoke(any()) } returns YearMonth.of(2025, 1) }, rewind, mockk()
        )
        try {
            val input = assertNotNull(manual.state.value.content).blockHeight
            input.onValueChange(NumberTextFieldInnerState.fromAmount(2500000.toBigDecimal()))
            val entered = assertNotNull(manual.state.first { it.content?.primaryButton?.isEnabled == true }.content)
            val estimated = assertNotNull(estimate.state.first { it.content != null }.content)
            for (action in listOf(entered.primaryButton, estimated.primaryButton)) {
                action.onClick()
                runCurrent()
                action.onClick()
                runCurrent()
            }
            entered.onBack()
            estimated.onBack()
            verify(exactly = 0) { router.back() }
            coVerify(exactly = 2) { rewind(any()) }
        } finally {
            manual.viewModelScope.cancel()
            estimate.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
