package co.electriccoin.zcash.ui

import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ExternalGiftScannerNavigationTest {
    @Test
    fun aSecondExternalLinkKeepsTheScannerAfterTheRouterBackoffHasElapsed() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                graph = createGraph(startDestination = HomeArgs) {
                    composable<HomeArgs> {}
                    composable<ScanGiftCardArgs> {}
                }
            }
            val origin = checkNotNull(nav.currentBackStackEntry)
            val router = NavigationRouterImpl()
            val navigator = NavigatorImpl(mockk(), nav, KeyboardManager(false, null), mockk(), mockk(), mockk())
            val store = GiftCardLinkStoreImpl()
            val open = NavigateToRedeemGiftCardUseCase(mockk(), store, router)
            backgroundScope.launch {
                router.observePipeline().collect { command ->
                    when (command) {
                        is NavigationCommand -> navigator.executeCommand(command)
                        is CustomNavigationCommand -> navigator.executeCommand(command)
                    }
                }
            }
            runCurrent()

            store.requestInAppScan()
            open.openRequestedInAppScan()
            runCurrent()
            val scanner = checkNotNull(nav.currentBackStackEntry)
            assertTrue(scanner.toRoute<ScanGiftCardArgs>().isFromExternalLink)

            advanceTimeBy(501)
            store.requestInAppScan()
            open.openRequestedInAppScan()
            runCurrent()
            assertFalse(store.isInAppScanRequested.value)
            assertEquals(scanner.id, nav.currentBackStackEntry?.id)
            assertTrue(nav.popBackStack())
            assertEquals(origin.id, nav.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
