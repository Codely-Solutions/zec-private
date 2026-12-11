package co.electriccoin.zcash.ui.common.usecase

import androidx.lifecycle.viewModelScope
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
    fun aSecondConsentCheckCannotApproveTheEarlierTap() = runTest {
        val access = AppAccessSession().apply { unlock() }
        val visit = ScreenVisit()
        val entered = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        var accepted: Boolean? = null
        val reminder = mockk<RemindWalletBackupLaterUseCase> {
            every { grant } returns access.grant
            coEvery { this@mockk("backup", visit, access.grant.value, true, any()) } coAnswers {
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
        val postpone = RemindWalletBackupLaterUseCase(store, navigator, WalletWriteAccess(), access, mockk())
        var consent = true
        launch { postpone("backup", visiting, grant, persistConsent = true) { consent } }
        ready.await()
        consent = false
        continueWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf(false), writes)
        verify(exactly = 0) { navigator.custom(any()) }

        consent = true
        postpone("backup", visiting, grant, persistConsent = true) { consent }
        assertEquals(listOf(false, true), writes)
        verify(exactly = 1) { navigator.custom(any()) }

        postpone("backup", visiting, grant, persistConsent = true) { consent }
        assertEquals(listOf(false, true), writes)
        verify(exactly = 2) { navigator.custom(any()) }
    }
}
