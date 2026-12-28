package co.electriccoin.zcash.ui.screen.deletewallet

import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class ResetErrorLifecycleTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aSupersededResetErrorCannotStartOrDismissTheCurrentRetry() = runTest {
        val attemptOne = CompletableDeferred<Unit>()
        val attemptTwo = CompletableDeferred<Unit>()
        val attemptThree = CompletableDeferred<Unit>()
        val outcomes = listOf(attemptOne, attemptTwo, attemptThree).iterator()
        val reset = mockk<ResetZashiUseCase>()
        every { reset.isPending } returns MutableStateFlow(false)
        every { reset.isRunning } returns MutableStateFlow(false)
        every { reset.failedAttempt } returns MutableStateFlow(null)
        coEvery { reset(keepFiles = true, any(), any()) } coAnswers { outcomes.next().await() }
        val errors = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true))
        val vm = ResetZashiVM(mockk(relaxed = true), reset, errors, AppAccessSession().apply { unlock() })

        try {
            assertNotNull(vm.state.value.content).buttonState.onClick()
            val confirmation = vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            assertNotNull(confirmation).primaryAction.onClick()
            vm.state.first { it.isLoading && it.error == null }
            attemptOne.completeExceptionally(IllegalStateException("Synthetic reset failure"))
            val first = assertIs<LceError.BottomSheet>(vm.state.first { it.error != null }.error).state
            first.primaryAction.onClick()
            vm.state.first { it.isLoading && it.error == null }
            attemptTwo.completeExceptionally(IllegalStateException("Synthetic retry failure"))
            val second = assertIs<LceError.BottomSheet>(vm.state.first { it.error != null }.error).state

            first.onBack()
            first.primaryAction.onClick()
            runCurrent()
            val current = assertIs<LceError.BottomSheet>(vm.state.value.error).state
            assertSame(second.primaryAction.onClick, current.primaryAction.onClick)
            assertSame(second.onBack, current.onBack)
            coVerify(exactly = 2) { reset(keepFiles = true, any(), any()) }

            second.primaryAction.onClick()
            vm.state.first { it.isLoading && it.error == null }
            attemptThree.complete(Unit)
            val completed = vm.state.first { !it.isLoading }
            assertNull(completed.error)
            assertEquals(true, completed.content?.checkboxState?.isChecked)
            coVerify(exactly = 3) { reset(keepFiles = true, any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun cancelledOrReplacedSheetsCannotStartResetOrDismissANewerReview() = runTest {
        val reset = mockk<ResetZashiUseCase>(relaxUnitFun = true)
        every { reset.isPending } returns MutableStateFlow(false)
        every { reset.isRunning } returns MutableStateFlow(false)
        every { reset.failedAttempt } returns MutableStateFlow(null)
        val errors = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true))
        val vm = ResetZashiVM(mockk(relaxed = true), reset, errors, AppAccessSession().apply { unlock() })
        try {
            val start = assertNotNull(vm.state.value.content).buttonState.onClick
            start()
            val old = vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            assertNotNull(old)
            old.onBack()
            old.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 0) { reset(any(), any(), any()) }
            start()
            val fresh = vm.state.first {
                it.content?.confirmationDialog != null && it.content.confirmationDialog !== old
            }.content?.confirmationDialog
            old.onBack()
            old.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 0) { reset(any(), any(), any()) }
            assertNotNull(fresh).primaryAction.onClick()
            runCurrent()
            fresh.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 1) { reset(true, any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun changingBackupChoiceRevokesTheOldWarningAndReviewsTheDeletion() = runTest {
        val reset = mockk<ResetZashiUseCase>(relaxUnitFun = true)
        every { reset.isPending } returns MutableStateFlow(false)
        every { reset.isRunning } returns MutableStateFlow(false)
        every { reset.failedAttempt } returns MutableStateFlow(null)
        val errors = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true))
        val vm = ResetZashiVM(mockk(relaxed = true), reset, errors, AppAccessSession().apply { unlock() })
        try {
            val start = assertNotNull(vm.state.value.content)
            start.buttonState.onClick()
            val first = vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            assertEquals(stringRes(R.string.deleteWallet_sheet_msg), assertNotNull(first).message)
            start.checkboxState.onClick()
            first.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 0) { reset(any(), any(), any()) }
            val delete = vm.state.first { it.content?.checkboxState?.isChecked == false }.content
            assertNotNull(delete).buttonState.onClick()
            val review = vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            assertEquals(stringRes(R.string.deleteWallet_sheet_delete), assertNotNull(review).message)
            review.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 1) { reset(false, any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun pendingScreenAndFailureButtonsKeepTheirOriginalGrant() = runTest {
        val failure = ResetZashiUseCase.PendingResetFailure(requiresRestart = false)
        val reset = mockk<ResetZashiUseCase>()
        every { reset.isPending } returns MutableStateFlow(true)
        every { reset.isRunning } returns MutableStateFlow(false)
        every { reset.failedAttempt } returns MutableStateFlow(failure)
        every { reset.dismissFailure(failure) } returns true
        val access = AppAccessSession().apply { unlock() }
        val grant = assertNotNull(access.capture())
        val errors = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true))
        val vm = ResetZashiVM(mockk(relaxed = true), reset, errors, access)
        val checkout = vm.bindRecovery(assertNotNull(vm.state.value.content), grant, { grant() }, {})
        val error = assertIs<LceError.BottomSheet>(vm.pendingError(failure, grant) { grant() }).state

        try {
            access.lock()
            access.unlock()
            checkout.buttonState.onClick()
            error.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 0) { reset(any(), any(), any()) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
