package co.electriccoin.zcash.ui.screen.home.backup

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupReminderStore
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.RemindWalletBackupLaterUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupLockoutDuration
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WalletBackupInfoConsentTest {
    private val dispatcher = StandardTestDispatcher()
    private val access = AppAccessSession().apply { unlock() }
    private lateinit var router: NavigationRouterImpl
    private val entry = ActiveNavigationEntry("backup-info", null)
    private val preferences = mockk<PreferenceProvider> {
        coEvery { getString(PreferenceKey("wallet_backup_reminder")) } returns null
    }
    private val store = WalletBackupReminderStore(
        mockk<EncryptedPreferenceProvider> { coEvery { this@mockk() } returns preferences },
        mockk { coEvery { get() } returns 0 },
        mockk { coEvery { get() } returns null },
    )
    private var writes = 0
    private val entered = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()

    @BeforeTest
    fun prepare() {
        Dispatchers.setMain(dispatcher)
        router = NavigationRouterImpl()
        router.registerEntryObserver().update(entry)
        coEvery { preferences.putStringsWithRollbackIfAllowed(any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            secondArg<() -> Boolean>()().also { if (it) writes++ }
        }
    }

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    @Test
    fun withdrawingConsentWhileTheWriteWaitsPreventsTheReminderAndClose() = runTest(dispatcher) {
        val vm = renderWithConsent()
        assertNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()
        assertTrue(entered.isCompleted)

        assertNotNull(vm.state.value?.checkboxState).onClick()
        runCurrent()
        assertFalse(assertNotNull(vm.state.value).secondaryButton.isEnabled)
        release.complete(Unit)
        runCurrent()

        assertEquals(0, writes)
        assertTrue(router.pendingNavigation.commands.value.isEmpty())
    }

    @Test
    fun retainedActionCannotAdoptANewUnlockAndFreshActionStillWorks() = runTest(dispatcher) {
        val vm = renderWithConsent()
        val original = assertNotNull(vm.state.value).secondaryButton
        access.lock()
        access.unlock()
        runCurrent()

        original.onClick()
        runCurrent()
        assertFalse(entered.isCompleted)
        release.complete(Unit)
        assertNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()

        assertEquals(1, writes)
        assertNotNull(router.pendingNavigation.commands.value[entry.id])
    }

    private fun TestScope.renderWithConsent(): WalletBackupInfoViewModel {
        val vm = WalletBackupInfoViewModel(
            mockk {
                every { observe() } returns flowOf(WalletBackupData.Available(WalletBackupLockoutDuration.TWO_DAYS))
            },
            mockk { every { observe() } returns flowOf(false) },
            router,
            RemindWalletBackupLaterUseCase(router, store, WalletWriteAccess(), access, mockk()),
            entry.id,
        )
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertNotNull(vm.state.value?.checkboxState).onClick()
        runCurrent()
        return vm
    }
}
