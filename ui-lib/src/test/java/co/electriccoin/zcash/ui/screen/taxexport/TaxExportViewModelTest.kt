package co.electriccoin.zcash.ui.screen.taxexport

import co.electriccoin.zcash.ui.common.usecase.IncompleteHistory
import co.electriccoin.zcash.ui.common.usecase.EmptyExportYear
import co.electriccoin.zcash.ui.common.usecase.MissingExportFee
import co.electriccoin.zcash.ui.common.usecase.MissingExportDate
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import androidx.lifecycle.SavedStateHandle
import cash.z.ecc.android.sdk.model.AccountUuid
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
    fun yearSelectionPersistsAndOnlyTheVisibleYearCanBeShared() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val selected = mockk<ZodlAccount>()
        val export = mockk<ExportTaxUseCase>()
        val saved = SavedStateHandle()
        fun create() = TaxExportViewModel(
            mockk { every { observe() } returns flowOf(selected) }, saved, export, mockk(relaxed = true)
        )
        val vm = create()
        try {
            val before = vm.createState(selected, vm.progress.value, "tax") { { true } }
            val current = before.years().last
            assertEquals(current - 1, before.year)
            before.onYear(current + 1)
            assertEquals(before.year, vm.selectedYear.value)
            before.onYear(current)
            before.exportButton.onClick()
            runCurrent()
            coVerify(exactly = 0) { export(selected, any(), any(), false, any()) }
            val restored = create()
            try {
                val now = restored.createState(selected, restored.progress.value, "tax") { { true } }
                assertEquals(current, now.year)
                coEvery { export(selected, any(), current, false, any()) } coAnswers {
                    kotlinx.coroutines.awaitCancellation()
                }
                now.exportButton.onClick()
                now.onYear(before.year)
                runCurrent()
                assertEquals(current, restored.selectedYear.value)
                coVerify(exactly = 1) { export(selected, any(), current, false, any()) }
            } finally {
                restored.viewModelScope.cancel()
            }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun oneApprovalAllowsOnlyOneHandoffEvenAfterRecreation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val selected = mockk<ZodlAccount>()
        val export = mockk<ExportTaxUseCase>()
        val ready = CompletableDeferred<Unit>()
        val saved = SavedStateHandle()
        coEvery { export(selected, any(), any(), false, any()) } coAnswers {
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
                coVerify(exactly = 1) { export(selected, any(), any(), false, any()) }
            } finally {
                restored.viewModelScope.cancel()
            }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun exportExplanationStaysWithTheSelectedAccountAndYear() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        fun account(id: Byte) = mockk<ZodlAccount> {
            every { sdkAccount.accountUuid } returns AccountUuid.new(ByteArray(16) { id })
        }
        val selected = account(1)
        val export = mockk<ExportTaxUseCase>()
        val vm = TaxExportViewModel(
            mockk { every { observe() } returns flowOf(selected) }, SavedStateHandle(), export, mockk()
        )
        try {
            fun state(wallet: ZodlAccount) = vm.createState(wallet, vm.progress.value, "tax") { { true } }
            coEvery { export(selected, any(), any(), false, any()) } throws kotlinx.coroutines.CancellationException()
            state(selected).exportButton.onClick()
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_failed), state(selected).error)
            coEvery { export(selected, any(), any(), false, any()) } throws MissingExportFee()
            state(selected).exportButton.onClick()
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_missingFee), state(selected).error)
            assertEquals(null, state(account(2)).error)
            coEvery { export(selected, any(), any(), false, any()) } throws MissingExportDate()
            state(selected).exportButton.onClick()
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_missingDate), state(selected).error)
            assertEquals(null, state(account(2)).error)
            coEvery { export(selected, any(), any(), false, any()) } throws IncompleteHistory()
            coEvery { export(selected, any(), any(), true, any()) } throws MissingExportFee()
            state(selected).exportButton.onClick()
            runCurrent()
            val warning = state(selected)
            assertEquals(stringRes(R.string.taxExport_incomplete), warning.error)
            assertEquals(null, state(account(2)).partialButton)
            val stale = requireNotNull(warning.partialButton)
            val previous = vm.progress.value
            val otherYear = vm.createState(selected, previous, "tax", warning.year - 1) { { true } }
            assertEquals(null, otherYear.error)
            assertEquals(null, otherYear.partialButton)
            warning.exportButton.onClick()
            runCurrent()
            assertFalse(previous == vm.progress.value)
            stale.onClick()
            runCurrent()
            coVerify(exactly = 0) { export(selected, any(), any(), true, any()) }
            requireNotNull(state(selected).partialButton).onClick()
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_missingFee), state(selected).error)
            coVerify(exactly = 1) { export(selected, any(), any(), true, any()) }
            coEvery { export(selected, any(), any(), false, any()) } throws EmptyExportYear()
            state(selected).exportButton.onClick()
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_emptyYear), state(selected).error)
            assertEquals(null, state(account(2)).error)
            state(selected).onYear(state(selected).year - 1)
            assertEquals(null, state(selected).error)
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
        coEvery { export(selected, any(), any(), false, any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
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
            coVerify(exactly = 1) { export(selected, any(), any(), false, any()) }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
