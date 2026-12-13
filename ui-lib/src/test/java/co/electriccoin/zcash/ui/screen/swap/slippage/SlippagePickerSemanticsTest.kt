package co.electriccoin.zcash.ui.screen.swap.slippage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class SlippagePickerSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun presetsExposeSelectionAndCanSelectAnotherPercentage() {
        var amount by mutableStateOf<BigDecimal?>(BigDecimal.ONE)
        compose.setContent {
            ZcashTheme {
                SlippagePicker(SlippagePickerState(amount = amount, onAmountChange = { amount = it }))
            }
        }

        compose.onNodeWithText("1%").assertIsSelected()
        compose.onNodeWithText("2%").assertIsNotSelected().performClick()

        compose.onNodeWithText("1%").assertIsNotSelected()
        compose.onNodeWithText("2%").assertIsSelected()
    }
}
