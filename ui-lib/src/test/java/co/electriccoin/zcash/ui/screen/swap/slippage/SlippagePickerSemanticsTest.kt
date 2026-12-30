package co.electriccoin.zcash.ui.screen.swap.slippage

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.common.compose.PrivateSheetField
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class SlippagePickerSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun customValueFieldGrowsAndAcceptsInputAtLargeFontScale() {
        var amount by mutableStateOf<BigDecimal?>(BigDecimal("15"))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                ZcashTheme {
                    SlippagePicker(SlippagePickerState(amount = amount, onAmountChange = { amount = it }))
                }
            }
        }

        val field = compose.onNode(hasSetTextAction())
        field.assertIsDisplayed()
        val bounds = field.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top > 40.dp)
        field.performTextReplacement("25")
        compose.runOnIdle { assertEquals(BigDecimal("25"), amount) }
    }

    @Test
    fun presetsExposeSelectionAndCanSelectAnotherPercentage() {
        var amount by mutableStateOf<BigDecimal?>(BigDecimal.ONE)
        compose.setContent {
            ZcashTheme {
                PrivateSheetField {
                    SlippagePicker(SlippagePickerState(amount = amount, onAmountChange = { amount = it }))
                }
            }
        }

        compose.onNodeWithText("1%").assertIsSelected()
        compose.onNode(hasSetTextAction()).performTextReplacement("3")
        compose.runOnIdle { assertEquals(BigDecimal("3"), amount) }
        compose.onNodeWithText("2%").assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals(BigDecimal("2"), amount) }

        compose.onNodeWithText("1%").assertIsNotSelected()
        compose.onNodeWithText("2%").assertIsSelected()
    }
}
