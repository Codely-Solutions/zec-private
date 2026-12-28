package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.SyncErrorVM
import co.electriccoin.zcash.ui.screen.error.ErrorVM
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.LceContent
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.Dispatchers
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.every
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import kotlinx.coroutines.test.runTest
import io.mockk.coVerify
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.junit.Test
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiagnosticShareTest {
    @Test
    fun reportOmitsExceptionMessagesCausesAndSourceFileNames() {
        val problem = IllegalStateException("sensitive", IllegalArgumentException("nested"))
        problem.stackTrace = Array(100) { StackTraceElement("Wallet", "sync", "private-file", it) }
        val frames = problem.reportFrames()
        assertEquals("java.lang.IllegalStateException", frames.lineSequence().first())
        assertEquals("Wallet.sync:0", frames.lines()[1])
        assertFalse(frames.contains("sensitive") || frames.contains("nested") || frames.contains("private-file"))
        assertFalse(frames.contains("Wallet.sync:12"))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun syncDialogWaitsForHandoffAndCancelsIfDismissed() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val router = mockk<NavigationRouter>(relaxed = true)
            val reports = mockk<SendEmailUseCase>()
            val error = SynchronizerError.Setup(IllegalStateException("fixture"))
            val gate = CompletableDeferred<Unit>()
            coEvery { reports(error, any()) } coAnswers {
                gate.await()
                secondArg<() -> Boolean>().invoke()
            }
            val vm = SyncErrorVM(
                ErrorArgs.SyncError(error), router, reports, mockk(), "sync",
                mockk { every { observe() } returns flowOf(false) },
            )
            vm.beginVisit()
            vm.state.value.support.onClick()
            vm.state.value.support.onClick()
            runCurrent()
            coVerify(exactly = 1) { reports(error, any()) }
            verify(exactly = 0) { router.back() }
            verify(exactly = 0) { router.custom(any()) }
            vm.state.value.onBack()
            verify(exactly = 1) { router.custom(any()) }
            io.mockk.clearMocks(router, answers = false)
            gate.complete(Unit)
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            vm.beginVisit()
            coEvery { reports(error, any()) } throws IllegalStateException("diagnostics unavailable")
            vm.state.value.support.onClick()
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            assertEquals(stringRes(co.electriccoin.zcash.ui.R.string.error_retry_share), vm.state.value.support.text)
            coEvery { reports(error, any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
            vm.state.value.support.onClick()
            runCurrent()
            assertEquals(true, vm.state.value.support.isLoading)
            testScheduler.advanceTimeBy(10_001)
            runCurrent()
            assertFalse(vm.state.value.support.isLoading)
            assertEquals(stringRes(co.electriccoin.zcash.ui.R.string.error_retry_share), vm.state.value.support.text)
            coEvery { reports(error, any()) } returns true
            vm.state.value.support.onClick()
            runCurrent()
            verify(exactly = 1) { router.custom(any()) }
            vm.endVisit()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun syncRecoveryUsesCurrentTorSettingsAndOnlyResetsForTheDisplayedVisit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val queued = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
            val router = mockk<NavigationRouter> { every { custom(capture(queued)) } returns Unit }
            val sync = mockk<SynchronizerProvider>(relaxed = true)
            val entry = mockk<NavBackStackEntry> { every { id } returns "sync" }
            val enabled = MutableStateFlow(true)
            val vm = SyncErrorVM(
                ErrorArgs.SyncError(SynchronizerError.Setup(IllegalStateException("fixture"))),
                router, mockk(), sync, "sync", mockk { every { observe() } returns enabled },
            )
            vm.beginVisit()
            runCurrent()
            val first = vm.state.value
            assertNotNull(first.torSettings).onClick()
            val settings = assertIs<NavigationCommand.FromEntry>(queued.single()(entry))
            assertEquals(NavigationCommand.Forward(listOf(TorSettingsArgs)), settings.resolve(entry))
            enabled.value = false
            vm.beginVisit()
            runCurrent()
            assertNull(vm.state.value.torSettings)
            enabled.value = true
            runCurrent()
            assertNotNull(vm.state.value.torSettings)
            first.tryAgain.onClick()
            assertEquals(1, queued.size)
            vm.state.value.tryAgain.onClick()
            val delayed = assertIs<NavigationCommand.FromEntry>(queued.last()(entry))
            vm.endVisit()
            assertNull(delayed.resolve(entry))
            verify(exactly = 0) { sync.resetSynchronizer() }

            vm.beginVisit()
            vm.state.value.tryAgain.onClick()
            val accepted = assertIs<NavigationCommand.FromEntry>(queued.last()(entry))
            assertEquals(NavigationCommand.Back, accepted.resolve(entry))
            assertNull(accepted.resolve(entry))
            verify(exactly = 1) { sync.resetSynchronizer() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun errorReportRetainsRetryAndRejectsRetiredVisits() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val router = mockk<NavigationRouter>(relaxed = true)
            val reports = mockk<SendEmailUseCase>()
            val error = IllegalStateException("fixture")
            val vm = ErrorVM(ErrorArgs.General(error), router, reports, mockk())
            val visit = ScreenVisit()
            val state = vm.state("error", visit)
            coEvery { reports(error, any()) } throws java.io.IOException("storage")
            state.negative.onClick()
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            val retry = stringRes(co.electriccoin.zcash.ui.R.string.error_retry_share)
            assertEquals(retry, vm.state("error", visit).negative.text)

            val gate = CompletableDeferred<Unit>()
            coEvery { reports(error, any()) } coAnswers {
                gate.await()
                secondArg<() -> Boolean>().invoke()
            }
            state.negative.onClick()
            state.negative.onClick()
            runCurrent()
            coVerify(exactly = 2) { reports(error, any()) }
            visit.end()
            vm.endVisit()
            gate.complete(Unit)
            runCurrent()
            state.negative.onClick()
            runCurrent()
            coVerify(exactly = 2) { reports(error, any()) }
            verify(exactly = 0) { router.custom(any()) }
            vm.state("error", ScreenVisit()).negative.onClick()
            runCurrent()
            verify(exactly = 1) { router.custom(any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun genericAndSyncReportsCheckAccessAfterDiagnostics() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val app = shadowOf(context)
        val diagnostics = mockk<GetSupportUseCase>()
        val access = AppAccessSession().apply { unlock() }
        var version = 0L
        val selection = mockk<SelectedAccountUUIDProvider> {
            every { revision } answers { version }
            every { selectionWritePending } returns false
        }
        val reports = SendEmailUseCase(context, diagnostics, mockk(), access, selection)
        val failure = IllegalStateException("fixture")
        coEvery { diagnostics() } throws java.io.IOException("storage")
        assertFalse(reports(failure))
        assertNull(app.nextStartedActivity)
        coEvery { diagnostics() } coAnswers {
            version += 2
            mockk(relaxed = true)
        }
        reports(failure)
        assertNull(app.nextStartedActivity)
        coEvery { diagnostics() } coAnswers {
            access.lock()
            access.unlock()
            mockk(relaxed = true)
        }
        reports(SynchronizerError.Processor(failure))
        assertNull(app.nextStartedActivity)
        coEvery { diagnostics() } returns mockk(relaxed = true)
        reports(SynchronizerError.Processor(failure))
        assertEquals(Intent.ACTION_CHOOSER, app.nextStartedActivity.action)
        access.lock()
        reports(failure)
        coVerify(exactly = 4) { diagnostics() }
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun preparingShieldReportsCannotOutliveTheOriginalUnlock() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val diagnostics = mockk<GetSupportUseCase>()
        val access = AppAccessSession().apply { unlock() }
        val reports = SendEmailUseCase(context, diagnostics, mockk(), access, mockk(relaxed = true))
        val app = shadowOf(context)
        coEvery { diagnostics() } coAnswers {
            access.lock()
            access.unlock()
            mockk(relaxed = true)
        }
        val failure = IllegalStateException("test exception")
        reports(failure, checkNotNull(access.capture()))
        val partial = SubmitResult.Partial(listOf("test-id"), listOf("not attempted"))
        val original = checkNotNull(access.capture())
        access.lock()
        access.unlock()
        reports(partial, original)
        assertNull(app.nextStartedActivity)
        reports(partial, checkNotNull(access.capture()))
        val chooser = app.nextStartedActivity
        @Suppress("DEPRECATION")
        val shared = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        val body = shared.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertEquals("The wallet did not submit every transaction.\nTransaction statuses:\nnot attempted", body)
        coVerify(exactly = 1) { diagnostics() }

        coEvery { diagnostics() } returns mockk(relaxed = true)
        reports(failure, checkNotNull(access.capture()))
        assertEquals(Intent.ACTION_CHOOSER, app.nextStartedActivity.action)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun operationErrorsKeepRetryOnFailureAndCancelSupportOnPauseOrRestart() = runTest {
        val reports = mockk<SendEmailUseCase>()
        val cause = IllegalStateException("operation")
        var dismissed = 0
        var restarted = 0
        val error = LceContent.Error(cause, { restarted++ }, { dismissed++ })
        val mapper = ErrorMapperUseCase(reports, mockk())
        val sheet = mapper.mapToState(error)
        val support = assertNotNull(sheet.state.secondaryAction)
        sheet.resume(this)
        coEvery { reports(cause, any()) } returns false
        support.onClick()
        runCurrent()
        assertEquals(0, dismissed)
        val gate = CompletableDeferred<Unit>()
        coEvery { reports(cause, any()) } coAnswers {
            gate.await()
            secondArg<() -> Boolean>().invoke()
        }
        support.onClick()
        support.onClick()
        runCurrent()
        sheet.pause()
        sheet.resume(this)
        support.onClick()
        runCurrent()
        sheet.state.primaryAction.onClick()
        gate.complete(Unit)
        runCurrent()
        coVerify(exactly = 3) { reports(cause, any()) }
        assertEquals(0, dismissed)
        assertEquals(1, restarted)
        sheet.pause()

        val reset = mapper.mapToState(error, isSupportFirst = true, blankSupportAllowed = { true })
        every { reports.sendBlankSupport(any()) } returnsMany listOf(false, true)
        reset.resume(this)
        reset.state.primaryAction.onClick()
        runCurrent()
        assertEquals(0, dismissed)
        reset.state.primaryAction.onClick()
        runCurrent()
        assertEquals(1, dismissed)
        coVerify(exactly = 3) { reports(cause, any()) }
        reset.pause()
    }

    @Test
    fun blankWalletSupportChecksAccessAndSharesNoWalletData() {
        val context = RuntimeEnvironment.getApplication()
        val diagnostics = mockk<GetSupportUseCase>()
        val useCase = SendEmailUseCase(context, diagnostics, mockk(), mockk(), mockk())
        val app = shadowOf(context)
        useCase.sendBlankSupport { false }
        assertNull(app.nextStartedActivity)

        useCase.sendBlankSupport { true }
        val chooser = app.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val shared = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("", shared.getStringExtra(Intent.EXTRA_TEXT))
        // Android may mirror the empty EXTRA_TEXT in a text-only ClipData item.
        shared.clipData?.let {
            assertEquals(1, it.itemCount)
            val item = it.getItemAt(0)
            assertEquals("", item.text.toString())
            assertNull(item.uri)
            assertNull(item.intent)
            assertNull(item.htmlText)
        }
        assertFalse(shared.hasExtra(Intent.EXTRA_STREAM))
        assertFalse(shared.hasExtra(Intent.EXTRA_EMAIL))
        coVerify(exactly = 0) { diagnostics() }
    }

    @Test(timeout = 30_000)
    fun diagnosticsRequireRecipientSelectionAndContainNoUpstreamAddress() {
        val context = RuntimeEnvironment.getApplication()
        val useCase = SendEmailUseCase(context, mockk(), mockk(), mockk(), mockk())
        useCase(
            address = stringRes("user-selected"),
            subject = stringRes("Diagnostic report"),
            message = stringRes("Review before sharing")
        )
        val launched = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, launched.action)
        @Suppress("DEPRECATION")
        val shared = launched.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, shared.action)
        assertEquals("text/plain", shared.type)
        assertNull(shared.data)
        assertFalse(shared.hasExtra(Intent.EXTRA_EMAIL))
        assertEquals("Diagnostic report", shared.getStringExtra(Intent.EXTRA_SUBJECT))
    }
}
