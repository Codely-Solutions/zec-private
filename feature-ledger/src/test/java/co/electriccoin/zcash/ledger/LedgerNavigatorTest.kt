package co.electriccoin.zcash.ledger

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.screen.connectledger.connect.LedgerConnectArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerNavigatorTest {
    @Test
    fun openingConnectClearsRepairTargetOnlyForTheAdmittedPicker() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val router = NavigationRouterImpl()
        val owner = router.registerEntryObserver()
        val repairs = mockk<LedgerRepairTargetRepository>(relaxed = true)
        val navigator = LedgerNavigatorImpl(router, repairs)
        val entry = mockk<NavBackStackEntry> { every { id } returns "picker" }
        val commands = Channel<CustomNavigationCommand>()
        owner.update(ActiveNavigationEntry("picker", null))
        try {
            backgroundScope.launch { router.observePipeline().collect { commands.send(it as CustomNavigationCommand) } }
            var eligible = true
            val revoked = launch { navigator.forwardToConnect("picker") { eligible } }
            val pending = commands.receive()
            eligible = false
            assertNull(pending.block(entry))
            revoked.join()
            verify(exactly = 0) { repairs.clear() }

            val accepted = launch { navigator.forwardToConnect("picker") { true } }
            val command = assertIs<NavigationCommand.ForEntry>(commands.receive().block(entry))
            assertEquals(NavigationCommand.Forward(listOf(LedgerConnectArgs)), command.buildCommand())
            command.acknowledge(true)
            accepted.join()
            verify(exactly = 1) { repairs.clear() }
        } finally {
            owner.close()
            Dispatchers.resetMain()
        }
    }
}
