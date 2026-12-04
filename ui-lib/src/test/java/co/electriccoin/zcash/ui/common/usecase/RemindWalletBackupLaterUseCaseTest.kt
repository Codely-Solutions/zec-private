package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupReminderStore
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RemindWalletBackupLaterUseCaseTest {
    @BeforeTest
    fun installMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun aWrittenReminderCanCloseTheReturningSheetWithoutIncrementingAgain() = runTest {
        val router = NavigationRouterImpl()
        val entry = ActiveNavigationEntry("backup", route = null)
        val host = router.registerEntryObserver()
        host.update(entry)
        val access = AppAccessSession().apply { unlock() }
        var commits = 0
        val reminders = mockk<WalletBackupReminderStore> {
            coEvery { postpone(true, any(), any()) } coAnswers {
                assertTrue(thirdArg<() -> Boolean>()())
                commits++
                host.update(entry.copy(hostResumed = false))
                true
            }
        }
        val remind = RemindWalletBackupLaterUseCase(router, reminders, WalletWriteAccess(), access, mockk())

        remind(true, entry.id, assertNotNull(remind.capture(entry.id)))
        assertEquals(1, commits)
        assertTrue(router.pendingNavigation.commands.value.isEmpty())

        host.update(entry)
        remind(true, entry.id, assertNotNull(remind.capture(entry.id)))
        assertEquals(1, commits)
        val command = assertNotNull(router.pendingNavigation.commands.value[entry.id])
        assertEquals(NavigationCommand.BackToRoot, command.buildCommand())
    }
}
