package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemoState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailMemo
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransactionDetailRowLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun retryReplacesTheErrorWithTheRecoveredMemo() {
        val loaded = mutableStateOf(false)
        compose.setContent {
            ZcashTheme {
                TransactionDetailMemo(
                    if (loaded.value) {
                        TransactionDetailMemosState(listOf(TransactionDetailMemoState(stringRes("sample"), {})))
                    } else {
                        TransactionDetailMemosState(null, onRetry = { loaded.value = true })
                    }
                )
            }
        }
        compose.onNodeWithText("Try loading the memo again").performClick()
        compose.onNodeWithText("sample").assertIsDisplayed()
    }

    @Test
    fun savedUpdateRemainsCompleteAtLargeTextAndNarrowWidth() {
        val timestamp = "20 November 2026, 12:00"
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 1.3f),
                LocalBalancesAvailable provides true,
            ) {
                ZcashTheme {
                    TransactionDetailInfoRow(
                        state = TransactionDetailInfoRowState(
                            stringRes("Last saved update"), stringRes(timestamp).withStyle()
                        ),
                        modifier = Modifier.width(360.dp),
                        wrapMessage = true,
                    )
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(timestamp).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(layouts)
        }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow, "The saved update timestamp must remain complete")
    }
}
