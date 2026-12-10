package co.electriccoin.zcash.ui

import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navigation
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletRootNavigationTest {
    @Test
    fun interruptedSetupReplacesRestoredFormAndKeepsInProcessSetup() {
        val form = RestoreTorArgs("prior-session", 500_000L)
        val first = navController().apply {
            installGraph()
            navigate(form)
        }
        first.showWalletRoot(SecretState.SETTING_UP) { error("Live setup must stay open") }
        assertEquals(form, first.currentBackStackEntry?.toRoute<RestoreTorArgs>())

        val restored = navController().apply {
            restoreState(assertNotNull(first.saveState()))
            installGraph()
        }
        assertEquals(form, restored.currentBackStackEntry?.toRoute<RestoreTorArgs>())

        restored.showWalletRoot(SecretState.INCOMPLETE) {}
        assertTrue(restored.currentDestination?.hasRoute<Onboarding>() == true)
        assertNull(restored.previousBackStackEntry)
    }

    private fun navController() = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
    }

    private fun NavHostController.installGraph() {
        graph = createGraph(startDestination = OnboardingGraph) {
            navigation<OnboardingGraph>(startDestination = Onboarding) {
                composable<Onboarding> {}
                composable<RestoreTorArgs> {}
            }
        }
    }
}
