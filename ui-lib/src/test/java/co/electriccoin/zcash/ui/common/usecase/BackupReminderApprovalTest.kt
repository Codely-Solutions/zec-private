package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.usecase.WalletBackupDecisionUseCase.Decision.CONSENT_AND_POSTPONE
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackup
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackupViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.assertIs
import kotlin.test.assertNull
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupReminderStore
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupInfoViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class BackupReminderApprovalTest {
    @Test
    fun repeatedHideAndExpiredShowCannotRevealTheRecoveryPhrase() = runTest {
        val access = AppAccessSession().apply { unlock() }
        val words = cash.z.ecc.android.sdk.model.SeedPhrase.new(
            cash.z.ecc.android.sdk.fixture.WalletFixture.Alice.seedPhrase
        )
        val wallet = mockk<cash.z.ecc.android.sdk.model.PersistableWallet> {
            every { seedPhrase } returns words
            every { birthday } returns null
        }
        var prompts = 0
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val vm = WalletBackupViewModel(
                walletBackupMessageUseCase = mockk { every { observe() } returns flowOf(WalletBackupData.Unavailable) },
                getPersistableWallet = mockk { every { observe() } returns flowOf(wallet) },
                args = WalletBackup(false),
                walletAccess = WalletWriteAccess(),
                backupFlag = mockk(),
                navigationRouter = mockk(),
                saveDecision = mockk { every { grant } returns access.grant },
                biometricRepository = mockk { coEvery { requestBiometrics(any()) } answers { prompts += 1 } },
                copyRecoveryToClipboard = mockk(),
            )
            fun state() = requireNotNull(vm.state.value).content
            runCurrent()
            val show = state().primaryButton
            show.onClick()
            runCurrent()
            assertEquals(true, state().seed.isRevealed)
            val hide = state().primaryButton
            hide.onClick()
            hide.onClick()
            runCurrent()
            assertEquals(false, state().seed.isRevealed)
            assertNull(state().copyPhrase)
            val beforePause = state().primaryButton
            vm.pause()
            show.onClick()
            beforePause.onClick()
            runCurrent()
            assertEquals(1, prompts)
            state().primaryButton.onClick()
            runCurrent()
            assertEquals(2, prompts)
            assertEquals(true, state().seed.isRevealed)
            vm.viewModelScope.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun committedConfirmationClosesOnlyTheCurrentReminderVisitAndSurvivesRestoration() = runTest {
        val access = AppAccessSession().apply { unlock() }
        val flag = MutableStateFlow(false)
        val entry = mockk<NavBackStackEntry> { every { id } returns "backup" }
        val router = mockk<NavigationRouter>()
        val command = io.mockk.slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(command)) } just Runs
        fun screen(reminder: Boolean) = WalletBackupViewModel(
            walletBackupMessageUseCase = mockk { every { observe() } returns flowOf(WalletBackupData.Unavailable) },
            getPersistableWallet = mockk { every { observe() } returns flowOf(null) },
            args = WalletBackup(reminder),
            walletAccess = WalletWriteAccess(),
            backupFlag = mockk { every { observe() } returns flag },
            navigationRouter = router,
            saveDecision = mockk { every { grant } returns access.grant },
            biometricRepository = mockk(),
            copyRecoveryToClipboard = mockk(),
        )
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val original = screen(true)
            runCurrent()
            assertEquals(false, original.confirmed.value)
            flag.value = true
            runCurrent()
            assertEquals(true, original.confirmed.value)
            val previous = ScreenVisit()
            original.closeConfirmed("backup", previous, access.grant.value)
            val pending = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
            previous.end()
            assertNull(pending.resolve(entry))
            val restored = screen(true)
            val manual = screen(false)
            runCurrent()
            assertEquals(true, restored.confirmed.value)
            assertEquals(false, manual.confirmed.value)
            restored.closeConfirmed("backup", ScreenVisit(), access.grant.value)
            val fresh = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
            assertEquals(NavigationCommand.BackToRoot, fresh.resolve(entry))
            listOf(original, restored, manual).forEach { it.viewModelScope.cancel() }
            runCurrent()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingWhileConfirmingRefusesTheFlagAndCannotNavigateAwayFromAnotherScreen() = runTest {
        val visit = ScreenVisit()
        val access = AppAccessSession().apply { unlock() }
        val router = mockk<NavigationRouter> { every { custom(any()) } just Runs }
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val writes = mutableListOf<Boolean>()
        val store = mockk<WalletBackupReminderStore> {
            coEvery { confirm(any()) } coAnswers {
                entered.complete(Unit)
                resume.await()
                firstArg<() -> Boolean>()().also { writes += it }
            }
        }
        val save = WalletBackupDecisionUseCase(store, router, WalletWriteAccess(), access, mockk())
        val decision = WalletBackupDecisionUseCase.Decision.CONFIRM
        launch { save("backup", visit, access.grant.value, decision) { true } }
        entered.await()
        visit.end()
        resume.complete(Unit)
        runCurrent()
        assertEquals(listOf(false), writes)
        verify(exactly = 0) { router.custom(any()) }
        save("backup", ScreenVisit(), access.grant.value, decision) { true }
        assertEquals(listOf(false, true), writes)
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun aSecondConsentCheckCannotApproveTheEarlierTap() = runTest {
        val access = AppAccessSession().apply { unlock() }
        val visit = ScreenVisit()
        val entered = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        var accepted: Boolean? = null
        val reminder = mockk<WalletBackupDecisionUseCase> {
            every { grant } returns access.grant
            coEvery { this@mockk("backup", visit, access.grant.value, CONSENT_AND_POSTPONE, any()) } coAnswers {
                entered.complete(Unit)
                continueWrite.await()
                accepted = arg<() -> Boolean>(4)()
            }
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = WalletBackupInfoViewModel(
            mockk {
                every { observe() } returns flowOf(WalletBackupData.Available(WalletBackupLockoutDuration.TWO_DAYS))
            },
            mockk { every { observe() } returns flowOf(false) },
            mockk(),
            reminder,
        )
        val observation = backgroundScope.launch { viewModel.state.collect {} }
        try {
            runCurrent()
            val checkbox = requireNotNull(requireNotNull(viewModel.state.value).checkboxState)
            checkbox.onClick()
            runCurrent()
            val checked = requireNotNull(viewModel.state.value)
            viewModel.postponeBackup("backup", visit, access.grant.value, true, checked.consentToken)
            entered.await()
            checkbox.onClick()
            checkbox.onClick()
            continueWrite.complete(Unit)
            runCurrent()
            assertEquals(false, accepted)
        } finally {
            observation.cancelAndJoin()
            viewModel.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun withdrawingConsentDuringAStagedWritePreventsTheCommitAndAllowsRetry() = runTest {
        val visiting = ScreenVisit()
        val access = AppAccessSession().apply { unlock() }
        val grant = access.grant.value
        val navigator = mockk<NavigationRouter> { every { custom(any()) } just Runs }
        val writes = mutableListOf<Boolean>()
        val ready = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        val store = mockk<WalletBackupReminderStore> {
            coEvery { postpone(true, any(), any()) } coAnswers {
                ready.complete(Unit)
                continueWrite.await()
                thirdArg<() -> Boolean>()().also { writes += it }
            }
        }
        val postpone = WalletBackupDecisionUseCase(store, navigator, WalletWriteAccess(), access, mockk())
        var consent = true
        launch { postpone("backup", visiting, grant, CONSENT_AND_POSTPONE) { consent } }
        ready.await()
        consent = false
        continueWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf(false), writes)
        verify(exactly = 0) { navigator.custom(any()) }

        consent = true
        postpone("backup", visiting, grant, CONSENT_AND_POSTPONE) { consent }
        assertEquals(listOf(false, true), writes)
        verify(exactly = 1) { navigator.custom(any()) }

        postpone("backup", visiting, grant, CONSENT_AND_POSTPONE) { consent }
        assertEquals(listOf(false, true), writes)
        verify(exactly = 2) { navigator.custom(any()) }
    }
}
