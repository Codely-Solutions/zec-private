package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class TransactionProgressLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unavailablePaymentRemovesIdsAndTheirHeadingButKeepsActivity() {
        var opened = false
        val unavailable = unavailablePaymentProgress { opened = true }
        val state = mutableStateOf(unavailable.copy(transactionIds = listOf(stringRes("fixture-id"))))
        compose.setContent { ZcashTheme { TransactionProgressView(state.value) } }
        compose.onNodeWithText("Transaction IDs").assertExists()
        compose.onNodeWithText("fixture-id").assertExists()

        compose.runOnIdle { state.value = unavailable }
        compose.onNodeWithText("fixture-id").assertDoesNotExist()
        compose.onNodeWithText("Transaction IDs").assertDoesNotExist()
        compose.onNodeWithText("Open Activity", ignoreCase = true).performClick()
        compose.runOnIdle { assertTrue(opened) }
    }
}
