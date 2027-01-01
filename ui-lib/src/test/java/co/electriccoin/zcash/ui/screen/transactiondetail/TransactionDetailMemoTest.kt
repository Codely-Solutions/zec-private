package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemoState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailMemo
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransactionDetailMemoTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun previewExpandsBeforeCopyAndOtherMessagesKeepTheirOwnActions() {
        val copied = mutableListOf<String>()
        val prefix = "Reference ".repeat(13)
        val long = prefix + "different address"
        val short = "Thank you"
        val messages = listOf(long, short).map { text ->
            TransactionDetailMemoState(stringRes(text)) { copied.add(text) }
        }
        compose.setContent { ZcashTheme { TransactionDetailMemo(TransactionDetailMemosState(messages)) } }

        compose.onNodeWithText(long).assertDoesNotExist()
        compose.onNodeWithText("$prefix...").performClick()
        compose.runOnIdle { assertEquals(emptyList(), copied) }
        compose.onNodeWithText(long).performClick()
        compose.onNodeWithText("View less").performClick()
        compose.onNodeWithText("$prefix...").performClick()
        compose.onNodeWithText(short).performClick()
        compose.runOnIdle { assertEquals(listOf(long, short), copied) }
    }
}
