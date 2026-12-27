package co.electriccoin.zcash.ui

import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import co.electriccoin.zcash.di.useCaseModule
import co.electriccoin.zcash.di.viewModelModule
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.DebugVM
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.SimulateSeedNotRelevantUseCase
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.db.DebugDBVM
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.db.ExecuteDebugDBQueryUseCase
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DebugRegistrationTest {
    @Test
    fun onlyDevelopmentBuildsRegisterDiagnosticDestinationsAndTools() {
        val controller = NavHostController(RuntimeEnvironment.getApplication())
        controller.navigatorProvider.addNavigator(ComposeNavigator())
        controller.navigatorProvider.addNavigator(DialogNavigator())
        val graph = controller.createGraph(startDestination = HomeArgs) {
            composable<HomeArgs> {}
            debugWalletRoutes()
        }
        val routes = graph.map { it.route }
        if (BuildConfig.DEBUG) {
            assertEquals(5, routes.size)
        } else {
            assertEquals(1, routes.size)
            val app = koinApplication { modules(viewModelModule, useCaseModule) }
            try {
                assertNull(app.koin.getOrNull<DebugVM>())
                assertNull(app.koin.getOrNull<DebugDBVM>())
                assertNull(app.koin.getOrNull<SimulateSeedNotRelevantUseCase>())
                assertNull(app.koin.getOrNull<ExecuteDebugDBQueryUseCase>())
            } finally {
                app.close()
            }
        }
    }
}
