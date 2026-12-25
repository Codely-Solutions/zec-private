package co.electriccoin.zcash.ui.screen.error

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.dialogComposable
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import io.mockk.mockk
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ErrorRestoreTest {
    @get:Rule val compose = createComposeRule()
    private val context = koinApplication {
        modules(module { single { NavigateToErrorUseCase(mockk()) } })
    }

    @After
    fun close() = context.close()

    @Test
    fun missingProcessLocalErrorsReturnToTheUnderlyingWallet() {
        lateinit var controller: NavHostController
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    CompositionLocalProvider(LocalNavController provides nav) {
                        NavHost(nav, startDestination = HomeArgs) {
                            composable<HomeArgs> { Text("Wallet home") }
                            dialogComposable<ErrorDialog> { AndroidErrorDialog(it) }
                            dialogComposable<ErrorBottomSheet> { AndroidErrorBottomSheet(it) }
                            dialogComposable<SyncErrorArgs> { SyncErrorScreen(it) }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
        for (route in listOf(ErrorDialog("gone"), ErrorBottomSheet("gone"), SyncErrorArgs("gone"))) {
            compose.runOnIdle { controller.navigate(route) }
            compose.waitForIdle()
            compose.runOnIdle { assertTrue(controller.currentDestination?.hasRoute<HomeArgs>() == true) }
        }
    }
}
