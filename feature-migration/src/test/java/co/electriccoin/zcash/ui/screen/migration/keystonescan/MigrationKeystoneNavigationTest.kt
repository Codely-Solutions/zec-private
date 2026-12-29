package co.electriccoin.zcash.ui.screen.migration.keystonescan

import android.app.Activity
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigatorImpl
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationKeystoneNavigationTest {
    @Test
    fun replacingTheSigningRoundRemovesBothQrScreens() = runTest {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val mode = MigrationMode.IMMEDIATE
            val review = MigrationReviewArgs(mode)
            val sign = MigrationKeystoneSignArgs(mode)
            val nav = NavHostController(activity).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                graph = createGraph(startDestination = review) {
                    composable<MigrationReviewArgs> {}
                    composable<MigrationKeystoneSignArgs> {}
                    composable<MigrationKeystoneScanArgs> {}
                    composable<MigrationScheduledArgs> {}
                }
                navigate(sign)
            }
            val navigator = NavigatorImpl(activity, nav, KeyboardManager(false, null), mockk(), mockk())
            for (next in listOf(sign, MigrationScheduledArgs)) {
                val previous = checkNotNull(nav.currentBackStackEntry).id
                val scan = MigrationKeystoneScanArgs(mode, "synthetic", 3, 7)
                nav.navigate(scan)
                assertEquals(scan, nav.currentBackStackEntry?.toRoute<MigrationKeystoneScanArgs>())
                navigator.executeCommand(NavigationCommand.ReplaceFrom(MigrationKeystoneSignArgs::class, listOf(next)))
                assertNotEquals(previous, nav.currentBackStackEntry?.id)
                assertEquals(review, nav.previousBackStackEntry?.toRoute<MigrationReviewArgs>())
            }
            nav.popBackStack()
            assertEquals(review, nav.currentBackStackEntry?.toRoute<MigrationReviewArgs>())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
