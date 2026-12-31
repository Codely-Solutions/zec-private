package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendShielded
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendTransparent
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemoState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailMemo
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionTimingRow
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionIdRow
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
    fun moreRevealsTheAddressBehindAContactOnlyWhileVisible() {
        val address = "u1" + "abcdefghij".repeat(14)
        val visible = mutableStateOf(true)
        var copied = false
        compose.setContent {
            ZcashTheme(balancesAvailable = visible.value) {
                SendShielded(
                    SendShieldStateFixture.new().copy(address = address, onTransactionAddressClick = { copied = true })
                )
            }
        }
        compose.onNodeWithText("Contact").assertIsDisplayed()
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText(address).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(copied)
            visible.value = false
        }
        compose.onNodeWithText(address, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Contact").assertIsDisplayed().assertHasNoClickAction()
    }

    @Test
    fun transparentReceiptExpandsAndCollapsesTheDestination() {
        val address = "t1" + "abcdefghijk".repeat(3)
        compose.setContent {
            ZcashTheme {
                SendTransparent(SendTransparentStateFixture.new(contact = null).copy(address = address))
            }
        }
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText(address).assertIsDisplayed()
        compose.onNodeWithText("Less").performClick()
        compose.onNodeWithText(address).assertDoesNotExist()
    }

    @Test
    fun receiptTimeWrapsAndHidesWithBalances() =
        checkWrapping("8 de noviembre de 2026, 12:00:00") { TransactionTimingRow(stringRes(it), false) }

    @Test
    fun fullIdWrapsAndRespectsHiddenBalances() =
        checkWrapping("a1".repeat(32)) { TransactionIdRow(stringRes(it), {}) }

    private fun checkWrapping(value: String, row: @androidx.compose.runtime.Composable (String) -> Unit) {
        val visible = mutableStateOf(true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 1.4f),
            ) {
                ZcashTheme(balancesAvailable = visible.value) {
                    androidx.compose.foundation.layout.Box(Modifier.width(272.dp)) {
                        row(value)
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(value, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount > 1)
        assertFalse(layouts.single().hasVisualOverflow)
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText(value, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("-----").assertHasNoClickAction()
    }

    @Test
    fun savedUpdateRemainsCompleteAtLargeTextAndNarrowWidth() {
        val timestamp = "20 November 2026, 12:00"
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 1.3f),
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
