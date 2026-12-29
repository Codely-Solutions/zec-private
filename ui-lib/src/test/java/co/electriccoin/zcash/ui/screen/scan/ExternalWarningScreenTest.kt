package co.electriccoin.zcash.ui.screen.scan

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.usecase.RescanQrUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.scan.thirdparty.AndroidThirdPartyScan
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanViewModel
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class ExternalWarningScreenTest {
    private var testContext: KoinApplication? = null

    @get:Rule(order = 0)
    val closeContext = object : ExternalResource() {
        override fun after() {
            testContext?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun resumedWarningDispatchesItsDisplayedBackThroughTheExitGuard() {
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> { every { custom(capture(pending)) } just Runs }
        val access = AppAccessSession().apply { unlock() }
        val wallet = mockk<WalletRepository> { every { secretState } returns MutableStateFlow(SecretState.READY) }
        val dependencies = module {
            viewModel { ThirdPartyScanViewModel(RescanQrUseCase(wallet, router), router, access) }
        }
        val context = koinApplication { modules(dependencies) }.also { testContext = it }
        lateinit var controller: NavHostController
        lateinit var back: OnBackPressedDispatcher
        val ready = mutableStateOf(true)
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    NavHost(nav, startDestination = HomeArgs) {
                        composable<HomeArgs> { Text("Wallet home") }
                        composable<ThirdPartyScan> { entry ->
                            AndroidThirdPartyScan(entry, walletRoutesAllowed = ready.value)
                        }
                    }
                }
            }
        }
        compose.runOnIdle { controller.navigate(ThirdPartyScan) }
        val caption = RuntimeEnvironment.getApplication().getString(R.string.deeplinkWarning_cta)
        compose.onNodeWithText(caption, ignoreCase = true).assertIsEnabled()
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.deeplinkWarning_desc)).assertExists()
        compose.runOnIdle { ready.value = false }
        compose.onNodeWithText(caption, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.deeplinkWarning_setup)).assertExists()
        compose.onNodeWithText(app.getString(R.string.deeplinkWarning_back), ignoreCase = true).performClick()
        compose.runOnIdle {
            val entry = requireNotNull(controller.currentBackStackEntry)
            val command = assertIs<NavigationCommand.FromEntry>(pending.captured.invoke(entry))
            assertEquals(NavigationCommand.Back, command.resolve(entry))
            pending.clear()
            back.onBackPressed()
            val entry = requireNotNull(controller.currentBackStackEntry)
            val command = assertIs<NavigationCommand.FromEntry>(pending.captured.invoke(entry))
            assertEquals(NavigationCommand.Back, command.resolve(entry))
        }
    }
}
