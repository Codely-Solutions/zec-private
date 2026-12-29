package co.electriccoin.zcash.ui.screen.swap

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.AssetCardState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.tryRequestFocus
import co.electriccoin.zcash.ui.screen.swap.ui.SwapAmountTextField
import co.electriccoin.zcash.ui.screen.swap.ui.SwapAmountTextFieldState
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapAmountLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun editingAcrossTheWrapPointKeepsFocusAndTheWholeDraft() {
        var firstAttempt: Boolean? = null
        compose.setContent {
            ZcashTheme {
                val field = remember { mutableStateOf(NumberTextFieldInnerState()) }
                val focus = remember { FocusRequester() }
                SwapAmountTextField(
                    focusRequester = focus,
                    modifier = Modifier.width(280.dp),
                    state = SwapAmountTextFieldState(
                        title = stringRes("From"),
                        max = null,
                        error = null,
                        token = AssetCardState.Data(
                            token = stringRes("ZEC"), bigIcon = imageRes(R.drawable.ic_send_zashi), onClick = null
                        ),
                        textFieldPrefix = imageRes(R.drawable.ic_send_zashi),
                        textField = NumberTextFieldState(field.value) { field.value = it },
                        secondaryText = stringRes(""),
                        onSwapChange = {},
                    ),
                )
                // SwapView requests focus from the parent after initial composition, before measurement.
                SideEffect { if (firstAttempt == null) firstAttempt = focus.tryRequestFocus() == true }
            }
        }
        compose.runOnIdle { assertTrue(firstAttempt == true, "Field missing at first focus request") }
        val field = compose.onNode(hasSetTextAction())
        field.assertIsFocused().performTextInput("0")
        val compact = field.fetchSemanticsNode().boundsInRoot.width
        field.performTextInput(".010000009")
        field.assertIsFocused().assertTextEquals("0.010000009")
        val expanded = field.fetchSemanticsNode().boundsInRoot.width
        assertTrue(expanded > compact, "Expanded field $expanded must exceed compact width $compact")
        field.performTextReplacement("1")
        field.assertIsFocused().assertTextEquals("1")
        assertTrue(field.fetchSemanticsNode().boundsInRoot.width <= compact)
    }
}
