package co.electriccoin.zcash.ui.screen.signkeystonetransaction

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionView
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class SigningUnavailableTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun signingFailureExplainsHowToRecoverAndProvidesAWayBack() {
        var closed = false
        compose.setContent {
            ZcashTheme {
                ReviewTransactionView(signingUnavailable(encodingFailed = true) { closed = true })
            }
        }
        compose.onNodeWithText("Unable to prepare Keystone signing").assertIsDisplayed()
        compose.onNodeWithText("Go back to prepare the payment again.").assertIsDisplayed()
        compose.onNodeWithText("Back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(closed) }
    }
}
