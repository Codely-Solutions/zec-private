package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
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
class OnUserSavedWalletBackupUseCaseTest {
    @BeforeTest
    fun installMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun relockInvalidatesThePendingAcknowledgementAndAFreshConfirmationCanSave() = runTest {
        val router = NavigationRouterImpl()
        val entry = ActiveNavigationEntry("backup", null)
        router.registerEntryObserver().update(entry)
        val appAccess = AppAccessSession().apply { unlock() }
        val readyToWrite = CompletableDeferred<Unit>()
        var writes = 0
        val flag = mockk<WalletBackupFlagStorageProvider> {
            coEvery { markBackedUpIfAllowed(any()) } coAnswers {
                readyToWrite.await()
                firstArg<() -> Boolean>()().also { if (it) writes++ }
            }
        }
        val save = OnUserSavedWalletBackupUseCase(router, flag, WalletWriteAccess(), appAccess, mockk())

        val pending = launch { save(entry.id, assertNotNull(save.capture(entry.id) { true })) }
        runCurrent()
        appAccess.lock()
        appAccess.unlock()
        readyToWrite.complete(Unit)
        pending.join()
        assertEquals(0, writes)
        assertTrue(router.pendingNavigation.commands.value.isEmpty())

        save(entry.id, assertNotNull(save.capture(entry.id) { true }))
        assertEquals(1, writes)
        val command = assertNotNull(router.pendingNavigation.commands.value[entry.id])
        assertEquals(NavigationCommand.BackToRoot, command.buildCommand())
    }
}
