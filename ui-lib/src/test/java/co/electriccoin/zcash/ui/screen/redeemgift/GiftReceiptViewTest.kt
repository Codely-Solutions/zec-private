package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h560dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GiftReceiptViewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun copyDoesNotCloseTheReceiptOrRequireAKnownAmount() {
        val actions = mutableListOf<String>()
        val receipt = RedeemGiftState.redeemed(
            received = null,
            onDone = { actions.add("close") },
            onCopyId = { actions.add("copy") },
        )
        compose.setContent { ZcashTheme { RedeemGiftView(receipt) } }
        compose.onNodeWithText("Copiar ID de transacción").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("copy"), actions) }
        val close = RuntimeEnvironment.getApplication().getString(R.string.general_close)
        compose.onNodeWithText(close).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("copy", "close"), actions) }
    }
}
