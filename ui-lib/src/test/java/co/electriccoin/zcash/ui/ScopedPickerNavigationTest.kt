package co.electriccoin.zcash.ui

import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.usecase.PickerRequests
import co.electriccoin.zcash.ui.common.usecase.dismissOrphan
import co.electriccoin.zcash.ui.common.usecase.returnFromPicker
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScopedPickerNavigationTest {
    @Test
    fun coveredPickerRejectsBackUntilUncoveredAndExpiredRouteCloses() = runTest {
        val env = Stack(false)
        val controller = env.controller
        val args = SwapAssetPickerArgs(onlyChainTicker = null)
        val owner = controller.currentBackStackEntry
        val result = async(start = CoroutineStart.UNDISPATCHED) { env.requests.open(args.requestId, args) }
        env.deliver()
        val entry = checkNotNull(controller.currentBackStackEntry)
        env.requests.attach(args.requestId) { controller.returnFromPicker(entry, owner) }
        controller.navigate(ScanGiftCardArgs())
        env.requests.finish(args.requestId, null)
        assertTrue(result.isActive)
        assertFalse(controller.dismissOrphan(entry))
        assertTrue(controller.popBackStack())
        env.requests.finish(args.requestId, "chosen")
        assertEquals("chosen", result.await())
        assertEquals(owner?.id, controller.currentBackStackEntry?.id)
        controller.navigate(args)
        assertTrue(controller.dismissOrphan(checkNotNull(controller.currentBackStackEntry)))
        assertEquals(owner?.id, controller.currentBackStackEntry?.id)
        env.stop()
    }

    @Test
    fun onlyOneQueuedOpenLandsAndReplacingDialogCancelsIt() = runTest {
        val env = Stack(true)
        val first = SwapAssetPickerArgs(onlyChainTicker = "eth")
        val second = SwapAssetPickerArgs(onlyChainTicker = "sol")
        val one = async(start = CoroutineStart.UNDISPATCHED) { env.requests.open(first.requestId, first) }
        val two = async(start = CoroutineStart.UNDISPATCHED) { env.requests.open(second.requestId, second) }
        env.deliver()
        val top = checkNotNull(env.controller.currentBackStackEntry)
        assertEquals(first, top.toRoute<SwapAssetPickerArgs>())
        assertNull(two.await())
        assertTrue(one.isActive)
        env.controller.navigate(ScanGiftCardArgs())
        assertNull(one.await())
        assertEquals(HomeArgs, env.controller.previousBackStackEntry?.toRoute<HomeArgs>())
        env.stop()
    }

    private class Stack(floating: Boolean) {
        val controller = NavHostController(RuntimeEnvironment.getApplication()).apply {
            setViewModelStore(androidx.lifecycle.ViewModelStore())
            navigatorProvider.addNavigator(ComposeNavigator())
            navigatorProvider.addNavigator(DialogNavigator())
            graph = createGraph(startDestination = HomeArgs) {
                composable<HomeArgs> {}
                if (floating) dialog<SwapAssetPickerArgs> {} else composable<SwapAssetPickerArgs> {}
                composable<ScanGiftCardArgs> {}
            }
        }
        private val origins = NavigationOrigins()
        val stop = origins.observe(controller)
        private val queued = mutableListOf<NavigationCommand.FromEntry>()
        private val router = mockk<NavigationRouter>()
        val requests = PickerRequests<String>(router)

        init {
            val caller = checkNotNull(controller.currentBackStackEntry)
            origins.bindOrigin { NavigationOrigin(caller.id) { true } }
            every { router.origins } returns origins
            every { router.custom(any()) } answers {
                val command = firstArg<(androidx.navigation.NavBackStackEntry?) -> NavigationCommand?>()
                queued.add(command(caller) as NavigationCommand.FromEntry)
            }
        }

        fun deliver() {
            queued.forEach {
                val command = it.resolve(controller.currentBackStackEntry)
                if (command is NavigationCommand.Forward) controller.navigate(command.routes.single())
            }
        }
    }
}
