package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.SyncErrorVM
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
            gate.complete(Unit)
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            vm.beginVisit()
            coEvery { reports(error, any()) } throws IllegalStateException("diagnostics unavailable")
            vm.state.value.support.onClick()
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            coEvery { reports(error, any()) } returns true
            vm.state.value.support.onClick()
            runCurrent()
            verify(exactly = 1) { router.custom(any()) }
            vm.endVisit()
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
        coVerify(exactly = 3) { diagnostics() }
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
        reports(SubmitResult.Partial(listOf("test"), listOf("pending")), checkNotNull(access.capture()))
        coVerify(exactly = 2) { diagnostics() }
        assertNull(app.nextStartedActivity)

        coEvery { diagnostics() } returns mockk(relaxed = true)
        reports(failure, checkNotNull(access.capture()))
        assertEquals(Intent.ACTION_CHOOSER, app.nextStartedActivity.action)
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
