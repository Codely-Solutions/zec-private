package co.electriccoin.zcash.ui.screen.error

import android.content.Intent
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.lightwallet.client.model.ResponseException
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.EngineFailure
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSupportUseCase
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveTransactionSubmitStateUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.support.model.SupportInfo
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressVM
import io.mockk.coVerify
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ErrorReportHandoffTest {
    @Test
    fun syncRetryWaitsForBroadcastAndOnlyRebuildsTheOriginalEngineFromItsEntry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (change in SyncRecoveryChange.entries) verifySyncRetry(change)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun TestScope.verifySyncRetry(change: SyncRecoveryChange) {
        val access = WalletTransportAccess()
        val onDrained = access.whileOperating { it.retainUntilDrain() }
        val entry = ActiveNavigationEntry("sync-error", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val commands = mutableListOf<NavigationCommand.ForEntry>()
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
            every { custom(any()) } answers {
                commands += firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(null) as NavigationCommand.ForEntry
            }
        }
        val session = AppAccessSession().apply { unlock() }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns MutableStateFlow(null) }
        val permission = WalletReportAccess(
            session, WalletWriteAccess(), ObserveSelectedWalletAccountUseCase(accounts), router
        )
        val exception = mockk<ResponseException> {
            every { code } returns 503
            every { cause } returns null
        }
        val engine = mockk<Synchronizer>()
        val failure = SynchronizerError.Processor(exception, WeakReference(engine))
        val episode = Any()
        val args = ErrorArgs.SyncError(failure, episode)
        val owner = NavigateToErrorUseCase(router)
        val route = owner.stage(args)
        assertTrue(route is SyncErrorArgs)
        val observation = MutableStateFlow<EngineFailure?>(EngineFailure(engine, failure, episode))
        val provider = mockk<SynchronizerProvider>(relaxed = true) {
            every { currentEngineFailure } answers { observation.value }
            every { engineFailureChanges } returns observation
            every { resetSynchronizerForFailure(any()) } answers {
                if (firstArg<EngineFailure>() !== observation.value) {
                    false
                } else {
                    access.retire(engine)
                    observation.value = null
                    resetSynchronizer()
                    true
                }
            }
        }
        val vm = SyncErrorVM(
            args, router, mockk(), provider, mockk<IsTorEnabledUseCase> { every { observe() } returns flowOf(false) },
            owner, permission, access, route, entry.id,
        )
        val states = backgroundScope.launch { vm.state.collect {} }
        try {
            runCurrent()
            val original = vm.bindRetry(vm.state.value, session, session.grant.value).tryAgain
            original.onClick()
            runCurrent()
            verify(exactly = 0) { provider.resetSynchronizer() }
            assertTrue(commands.isEmpty())
            when (change) {
                SyncRecoveryChange.ENGINE -> observation.value = EngineFailure(mockk(), failure)
                SyncRecoveryChange.REPEATED -> {
                    val latest = SynchronizerError.Processor(exception, WeakReference(engine))
                    observation.value = EngineFailure(engine, latest, episode)
                }
                SyncRecoveryChange.EPISODE -> {
                    val latest = SynchronizerError.Processor(exception, WeakReference(engine))
                    observation.value = EngineFailure(engine, latest)
                }
                SyncRecoveryChange.GENERIC -> {
                    observation.value = EngineFailure(engine, SynchronizerError.Setup(null), episode)
                }
                SyncRecoveryChange.RESOLVED -> observation.value = null
                SyncRecoveryChange.ENTRY -> active.value = ActiveNavigationEntry("other", null)
                SyncRecoveryChange.LOCK -> session.lock()
                SyncRecoveryChange.NONE -> Unit
            }
            runCurrent()
            val expected = if (change in setOf(SyncRecoveryChange.NONE, SyncRecoveryChange.REPEATED)) 1 else 0
            assertRetryUnavailableForChangedFailure(change, vm.state.value)
            onDrained()
            runCurrent()
            verify(exactly = expected) { provider.resetSynchronizer() }
            assertEquals(expected, commands.size)
            if (expected == 1) {
                assertEquals(entry.id, commands.single().sourceEntryId)
                assertTrue(access.isRetired(engine))
            }
            if (change == SyncRecoveryChange.LOCK) {
                session.unlock()
                original.onClick()
                runCurrent()
                verify(exactly = 0) { provider.resetSynchronizer() }
                val reopened = vm.bindRetry(vm.state.value, session, session.grant.value).tryAgain
                assertTrue(reopened.isEnabled)
                reopened.onClick()
                runCurrent()
                verify(exactly = 1) { provider.resetSynchronizer() }
                assertEquals(entry.id, commands.single().sourceEntryId)
            }
        } finally {
            states.cancel()
            vm.viewModelScope.cancel()
        }
    }

    private fun assertRetryUnavailableForChangedFailure(change: SyncRecoveryChange, state: SyncErrorState) {
        if (change in setOf(SyncRecoveryChange.RESOLVED, SyncRecoveryChange.GENERIC, SyncRecoveryChange.EPISODE)) {
            assertEquals(
                stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                state.tryAgain.text,
            )
            assertTrue(!state.tryAgain.isEnabled)
        }
    }

    private enum class SyncRecoveryChange { NONE, REPEATED, RESOLVED, EPISODE, GENERIC, ENGINE, ENTRY, LOCK }

    @Test
    fun uncertainShieldingOffersActivityAndNoFailureReport() {
        val router = mockk<NavigationRouter>(relaxed = true)
        val pending = SubmitResult.GrpcFailure(
            listOf("synthetic"),
            reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN,
        )
        val state = ErrorVM(
            ErrorArgs.ShieldingError(pending), mockk(), router, mockk(), mockk(), noReportAccess(),
        ).state.value

        assertEquals(stringRes(R.string.send_pendingShieldingTitle), state.title)
        val application = RuntimeEnvironment.getApplication()
        assertTrue(application.getString(R.string.send_pendingSdkStateInfo) in state.message.getString(application))
        assertTrue("synthetic" in state.message.getString(application))
        assertTrue("synthetic" !in state.message.getString(application, isHideBalances = true))
        assertNull(state.negative)
        state.positive.onClick()
        verify { router.replaceAll(ActivityHistoryArgs) }
    }

    @Test
    fun queuedBackOwnsTheErrorVisitBeforeAnotherActionCanReplaceIt() {
        val entryId = "error-visit"
        val pending = PendingNavigation()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry(entryId, null))
            every { pendingNavigation } returns pending
        }
        val uncertain = SubmitResult.GrpcFailure(
            emptyList(), reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN,
        )
        val error = ErrorVM(
            ErrorArgs.ShieldingError(uncertain),
            mockk(), router, mockk(), mockk(), noReportAccess(), sourceEntryId = entryId,
        )
        val sync = SyncErrorVM(
            ErrorArgs.SyncError(SynchronizerError.Setup(null)), router, mockk(), mockk(),
            mockk<IsTorEnabledUseCase> { every { observe() } returns flowOf(false) },
            mockk(), noReportAccess(), WalletTransportAccess(), sourceEntryId = entryId,
        )
        try {
            error.state.value.onBack()
            error.state.value.positive.onClick()
            assertEquals(NavigationCommand.Back, pending.commands.value[entryId]?.buildCommand?.invoke())
            pending.removeFor(entryId)
            sync.state.value.onBack()
            sync.state.value.switchServer.onClick()
            assertEquals(NavigationCommand.Back, pending.commands.value[entryId]?.buildCommand?.invoke())
        } finally {
            sync.viewModelScope.cancel()
            error.viewModelScope.cancel()
        }
    }

    @Test
    fun shieldingTimeoutKeepsItsSpecificExplanationAndReport() {
        val pending = SubmitResult.GrpcFailure(emptyList(), reason = SubmitResult.GrpcFailure.Reason.TIMEOUT)
        val state = ErrorVM(
            ErrorArgs.ShieldingError(pending), mockk(), mockk(), mockk(), mockk(), noReportAccess(),
        ).state.value

        assertEquals(stringRes(R.string.send_pendingTimeoutInfo), state.message)
        assertEquals(stringRes(R.string.send_report), state.negative?.text)
    }

    @Test
    fun walletReportsUseTheOriginalGrantAndOwnerAtTheChooser() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (route in Route.entries) {
                for (change in Change.entries) {
                    if (route == Route.MAPPER && change in setOf(Change.ACCOUNT, Change.QUEUED_BACK)) continue
                    assertReport(route, change)
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun walletlessRestoreOffersABlankSupportDraftWithoutCollectingDiagnostics() {
        val application = RuntimeEnvironment.getApplication()
        val diagnostics = mockk<GetSupportUseCase>()
        val access = WalletReportAccess(AppAccessSession(), WalletWriteAccess(), mockk(), mockk())
        val mapper = ErrorMapperUseCase(SendEmailUseCase(application, diagnostics, mockk()), mockk(), access)
        val failure = LceContent.Error(IllegalStateException("synthetic private detail"), {}, {})
        requireNotNull(mapper.mapToState(failure, supportWithoutDiagnostics = true).state.secondaryAction).onClick()
        val chooser = shadowOf(application).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val draft = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("", draft.getStringExtra(Intent.EXTRA_TEXT))
        coVerify(exactly = 0) { diagnostics() }
    }

    @Test
    fun retainedErrorCannotOpenSupportAfterRetryReplacesIt() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val diagnostics = mockk<GetSupportUseCase>()
        val access = WalletReportAccess(AppAccessSession(), WalletWriteAccess(), mockk(), mockk())
        val mapper = ErrorMapperUseCase(SendEmailUseCase(application, diagnostics, mockk()), mockk(), access)
        val operation = MutableLce<Unit>(this)
        operation.execute { error("Synthetic failure") }
        runCurrent()
        val failure = requireNotNull(operation.state.value.error)
        val sheet = mapper.mapToState(failure, supportWithoutDiagnostics = true).state

        sheet.primaryAction.onClick()
        requireNotNull(sheet.secondaryAction).onClick()
        assertNull(shadowOf(application).nextStartedActivity)
        runCurrent()

        val current = requireNotNull(operation.state.value.error)
        requireNotNull(mapper.mapToState(current, supportWithoutDiagnostics = true).state.secondaryAction).onClick()
        assertEquals(Intent.ACTION_CHOOSER, shadowOf(application).nextStartedActivity?.action)
        coVerify(exactly = 0) { diagnostics() }
    }

    @Test
    fun terminalSeedRecoveryOffersBlankSupportAndBoundResetReviewWithoutAnAccount() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val application = RuntimeEnvironment.getApplication()
        val session = AppAccessSession().apply { unlock() }
        val entry = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("error", null))
        val pending = PendingNavigation()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns entry
            every { pendingNavigation } returns pending
        }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns MutableStateFlow(null) }
        val writeAccess = WalletWriteAccess()
        val reportAccess = WalletReportAccess(
            session, writeAccess, ObserveSelectedWalletAccountUseCase(accounts), router,
        )
        val diagnostics = mockk<GetSupportUseCase>()
        val owner = NavigateToErrorUseCase(router)
        val args = ErrorArgs.SeedRecoveryFailed(reportAccess.captureWalletOwner())
        val route = owner.stage(args)
        val vm = ErrorVM(
            args, owner, router, SendEmailUseCase(application, diagnostics, mockk()), mockk(), reportAccess, route,
            sourceEntryId = "error",
        )
        try {
            fun bind() = requireNotNull(
                vm.bindBlankSupport(vm.state.value, "error", session, session.grant.value).negative
            )
            fun bindReset() = requireNotNull(vm.bindSeedReset("error", session, session.grant.value))
            val action = bind()
            val staleReset = bindReset()
            entry.value = entry.value?.copy(hostResumed = false)
            action.onClick()
            staleReset()
            assertEquals(null, shadowOf(application).nextStartedActivity)
            entry.value = entry.value?.copy(hostResumed = true)
            session.lock()
            session.unlock()
            action.onClick()
            staleReset()
            assertNull(shadowOf(application).nextStartedActivity)

            val fresh = bind()
            val freshReset = bindReset()
            entry.value = ActiveNavigationEntry("other", null)
            fresh.onClick()
            freshReset()
            assertTrue(pending.commands.value.isEmpty())
            assertNull(shadowOf(application).nextStartedActivity)
            entry.value = ActiveNavigationEntry("error", null)
            freshReset()
            val resetReview = requireNotNull(pending.commands.value["error"])
            assertEquals("error", resetReview.sourceEntryId)
            assertTrue(resetReview.isStillAllowed())
            val replacement = assertIs<NavigationCommand.Replace>(resetReview.buildCommand())
            val resetRoute = assertIs<SeedRecoveryResetArgs>(replacement.routes.single())
            assertEquals(args, owner.seedResetOwner(resetRoute))
            fresh.onClick()
            val chooser = shadowOf(application).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val draft = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals("", draft.getStringExtra(Intent.EXTRA_TEXT))
            vm.state.value.onBack()
            val close = requireNotNull(pending.commands.value["error"])
            freshReset()
            writeAccess.beginReset()
            assertFalse(resetReview.isStillAllowed())
            freshReset()
            assertTrue(close.isStillAllowed())
            assertTrue(close === pending.commands.value["error"])
            assertEquals(NavigationCommand.Back, close.buildCommand())
            fresh.onClick()
            assertNull(shadowOf(application).nextStartedActivity)
            coVerify(exactly = 0) { diagnostics() }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private suspend fun TestScope.assertReport(route: Route, change: Change) {
        val application = RuntimeEnvironment.getApplication()
        val session = AppAccessSession().apply { unlock() }
        val writeAccess = WalletWriteAccess()
        val selected = MutableStateFlow<WalletAccount?>(null)
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("error", null))
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
        }
        val permission = WalletReportAccess(session, writeAccess, ObserveSelectedWalletAccountUseCase(accounts), router)
        val release = CompletableDeferred<Unit>()
        val collecting = CompletableDeferred<Unit>()
        val diagnostics = mockk<GetSupportUseCase> {
            coEvery { this@mockk() } coAnswers {
                collecting.complete(Unit)
                release.await()
                mockk<SupportInfo> { every { toSupportString(any()) } returns "Synthetic diagnostics" }
            }
        }
        val owner = NavigateToErrorUseCase(router)
        val send = SendEmailUseCase(application, diagnostics, mockk())
        val failure = IllegalStateException("synthetic failure")
        val general = ErrorVM(
            ErrorArgs.General(failure), owner, router, send, mockk(), permission, sourceEntryId = "error",
        )
        val syncVm = SyncErrorVM(
            ErrorArgs.SyncError(SynchronizerError.Critical(failure)), router, send, mockk(),
            mockk<IsTorEnabledUseCase> { every { observe() } returns flowOf(false) }, owner, permission,
            WalletTransportAccess(), sourceEntryId = "error",
        )
        val partial = SubmitProposalState.Result(SubmitResult.Partial(listOf("synthetic-tx"), listOf("synthetic")))
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val progress = TransactionProgressVM(
            mockk<ObserveProposalUseCase> { every { observeNullable() } returns flowOf(mockk<TransactionProposal>()) },
            mockk<ObserveTransactionSubmitStateUseCase> { every { this@mockk() } returns flowOf(partial) },
            mockk(), mockk(relaxed = true), mockk(), send, clipboard, router, permission, sourceEntryId = "error",
        )
        val progressState = backgroundScope.launch { progress.state.collect {} }
        try {
            runCurrent()
            selected.value = EditAccountFixtures.zodl()
            runCurrent()
            if (route == Route.PARTIAL && change == Change.LOCK) {
                val currentEntry = requireNotNull(active.value)
                val copy = requireNotNull(progress.state.value?.secondaryButton).onClick
                copy()
                active.value = currentEntry.copy(hostResumed = false)
                copy()
                active.value = currentEntry
                session.lock()
                session.unlock()
                copy()
                runCurrent()
                requireNotNull(progress.state.value?.secondaryButton).onClick()
                verify(exactly = 2) { clipboard("synthetic-tx") }
            }
            val actions = reportActions(route, general, syncVm, progress) {
                val mapper = ErrorMapperUseCase(send, mockk(), permission)
                val state = mapper.mapToState(LceContent.Error(failure, {}, {})).state
                requireNotNull(state.secondaryAction).onClick()
            }
            actions.request()
            runCurrent()
            assertTrue(collecting.isCompleted)
            when (change) {
                Change.LOCK -> {
                    session.lock()
                    session.unlock()
                }
                Change.ACCOUNT -> selected.value = EditAccountFixtures.keystone()
                Change.RESET -> writeAccess.beginReset()
                Change.COVERED -> active.value = ActiveNavigationEntry("new-screen", null)
                Change.QUEUED_BACK -> actions.dismiss()
                Change.NONE -> Unit
            }
            runCurrent()
            release.complete(Unit)
            runCurrent()
            val allowed = change == Change.NONE
            val chooserAction = shadowOf(application).nextStartedActivity?.action
            assertEquals(if (allowed) Intent.ACTION_CHOOSER else null, chooserAction)
            val closesOwnedDialog = route in listOf(Route.GENERAL, Route.SYNC) &&
                (allowed || change == Change.QUEUED_BACK)
            verify(exactly = if (closesOwnedDialog) 1 else 0) { router.custom(any()) }
        } finally {
            general.viewModelScope.cancel()
            syncVm.viewModelScope.cancel()
            progress.viewModelScope.cancel()
            progressState.cancel()
        }
    }

    private fun reportActions(
        route: Route,
        general: ErrorVM,
        sync: SyncErrorVM,
        progress: TransactionProgressVM,
        mapper: () -> Unit,
    ) = when (route) {
        Route.GENERAL -> ReportActions(requireNotNull(general.state.value.negative).onClick, general.state.value.onBack)
        Route.SYNC -> ReportActions(sync.state.value.support.onClick, sync.state.value.onBack)
        Route.PARTIAL -> requireNotNull(progress.state.value).let {
            ReportActions(requireNotNull(it.primaryButton).onClick, it.onBack)
        }
        Route.MAPPER -> ReportActions(mapper) { error("Transient reports close their own content on Report") }
    }

    private data class ReportActions(val request: () -> Unit, val dismiss: () -> Unit)

    private enum class Change { LOCK, ACCOUNT, RESET, COVERED, QUEUED_BACK, NONE }
    private enum class Route { GENERAL, SYNC, PARTIAL, MAPPER }
}
