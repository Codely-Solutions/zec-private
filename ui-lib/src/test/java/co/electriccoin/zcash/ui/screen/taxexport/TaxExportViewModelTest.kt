package co.electriccoin.zcash.ui.screen.taxexport

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class TaxExportViewModelTest {
    @Test
    fun oneApprovalAllowsOnlyOneHandoffEvenAfterRecreation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val selected = mockk<ZodlAccount>()
        val export = mockk<ExportTaxUseCase>()
        val ready = CompletableDeferred<Unit>()
        val saved = SavedStateHandle()
        coEvery { export(selected, any(), any()) } coAnswers {
            ready.await()
            secondArg<() -> Unit>().invoke()
            true
        }
        fun create() = TaxExportViewModel(
            mockk { every { observe() } returns flowOf(selected) }, saved, export, mockk(relaxed = true)
        )
        val vm = create()
        try {
            val action = vm.createState(selected, vm.progress.value, "tax") { { true } }.exportButton.onClick
            action()
            action()
            runCurrent()
            assertEquals(TaxExportViewModel.Progress.BUSY, vm.progress.value)
            ready.complete(Unit)
            runCurrent()
            action()
            val restored = create()
            try {
                val state = restored.createState(selected, restored.progress.value, "tax") { { true } }
                assertFalse(state.exportButton.isEnabled)
                state.exportButton.onClick()
                runCurrent()
                coVerify(exactly = 1) { export(selected, any(), any()) }
            } finally {
                restored.viewModelScope.cancel()
            }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backCancelsAndExpiredVisitRejectsNewClicks() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val selected = mockk<ZodlAccount>()
        val export = mockk<ExportTaxUseCase>()
        coEvery { export(selected, any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val vm = TaxExportViewModel(
            mockk { every { observe() } returns flowOf(selected) },
            SavedStateHandle(), export, mockk(relaxed = true)
        )
        try {
            var current = true
            val state = vm.createState(selected, vm.progress.value, "tax") { { current } }
            state.exportButton.onClick()
            runCurrent()
            state.onBack()
            runCurrent()
            assertEquals(TaxExportViewModel.Progress.READY, vm.progress.value)
            current = false
            state.exportButton.onClick()
            runCurrent()
            coVerify(exactly = 1) { export(selected, any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
