package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseScreen
import io.mockk.mockk
import io.mockk.verify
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
        compose.setContent { ZcashTheme { AddressReuseScreen(router) } }
        compose.onNodeWithText(reason, substring = true).assertIsDisplayed()
        val ok = RuntimeEnvironment.getApplication().getString(co.electriccoin.zcash.ui.design.R.string.general_ok)
        compose.onNodeWithText(ok).assertIsDisplayed().performClick()
        compose.waitForIdle()
        verify(exactly = 1) { router.back() }
    }
}
