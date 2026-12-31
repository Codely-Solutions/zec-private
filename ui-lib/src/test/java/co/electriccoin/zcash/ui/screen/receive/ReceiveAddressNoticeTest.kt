package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseScreen
import io.mockk.mockk
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.material3.Text
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableState
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableView
import co.electriccoin.zcash.ui.dialogComposable
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import io.mockk.every
import kotlin.test.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class ReceiveAddressNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun explainsLinkability() = checkNotice("compare addresses")

    @Test
    @Config(qualifiers = "es-w360dp-h640dp")
    fun explainsLinkabilityInSpanish() = checkNotice("comparen direcciones")

    private fun checkNotice(reason: String) {
        val router = mockk<NavigationRouter>(relaxed = true)
        lateinit var controller: NavHostController
        every { router.custom(any()) } answers {
            val block = firstArg<(androidx.navigation.NavBackStackEntry?) -> NavigationCommand?>()
            val close = block(controller.currentBackStackEntry) as NavigationCommand.FromEntry
            assertSame(NavigationCommand.Back, close.resolve(controller.currentBackStackEntry))
            check(controller.popBackStack())
        }
        compose.setContent {
            val nav = rememberNavController()
            controller = nav
            ZcashTheme {
                NavHost(nav, startDestination = RequestArgs(ReceiveAddressType.Unified.ordinal)) {
                    composable<RequestArgs> { Text("Request") }
                    dialogComposable<ExchangeRateUnavailableArgs> {
                        ExchangeRateUnavailableView(ExchangeRateUnavailableState.preview)
                    }
                    dialogComposable<AddressReuseArgs> { AddressReuseScreen(it.id, router) }
                }
            }
        }
        compose.runOnIdle {
            controller.navigate(ExchangeRateUnavailableArgs)
            controller.navigate(AddressReuseArgs)
        }
        compose.onNodeWithText(reason, substring = true).assertIsDisplayed()
        val ok = RuntimeEnvironment.getApplication().getString(co.electriccoin.zcash.ui.design.R.string.general_ok)
        compose.onNodeWithText(ok).assertIsDisplayed().performClick()
        compose.onNodeWithText("Continue in ZEC").assertIsDisplayed()
    }
}
