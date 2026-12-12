package co.electriccoin.zcash.ui

import android.app.Activity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalGiftScannerNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun repeatedExternalGiftLinksKeepTheSameScannerAndOneBackStep() {
        lateinit var controller: NavHostController
        compose.setContent {
            controller = rememberNavController()
            NavHost(controller, startDestination = HomeArgs) {
                composable<HomeArgs> {}
                composable<ScanGiftCardArgs> {}
            }
        }
        compose.runOnIdle {
            runTest {
                val navigator = NavigatorImpl(mockk<Activity>(), controller, mockk<KeyboardManager>(relaxed = true))
                val requests = LaunchNavigationRequests()
                val home = checkNotNull(controller.currentBackStackEntry).id
                requests.requestGiftScan()
                requests.deliver(true, { true }, navigate = navigator::executeLaunchCommand)
                val scanner = checkNotNull(controller.currentBackStackEntry)
                assertEquals(ScanGiftCardArgs(true), scanner.toRoute<ScanGiftCardArgs>())

                requests.requestGiftScan()
                requests.deliver(true, { true }, navigate = navigator::executeLaunchCommand)
                assertEquals(scanner.id, controller.currentBackStackEntry?.id)
                assertTrue(requests.saveExternalScans().isEmpty())
                assertTrue(controller.popBackStack())
                assertEquals(home, controller.currentBackStackEntry?.id)
            }
        }
    }
}
