package co.electriccoin.zcash.ui.screen.exchangerate.picker

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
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

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class CurrencyChoiceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun renderedCurrencyRowsAnnounceTheCurrentSelectionAndCanSelectAnotherCurrency() {
        val preview = CurrencyConversionPickerState.preview
        val items = (preview.data as CurrencyConversionPickerDataState.Success).items
        var selected by mutableStateOf(items.first().key)
        compose.setContent {
            ZcashTheme {
                CurrencyConversionPickerView(preview.copy(data = CurrencyConversionPickerDataState.Success(
                    items.map { item ->
                        item.copy(isSelected = item.key == selected, onClick = { selected = item.key })
                    }
                )))
            }
        }

        compose.onNodeWithText("USD").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("EUR").assertIsDisplayed().assertIsNotSelected().performClick()

        compose.onNodeWithText("USD").assertIsNotSelected()
        compose.onNodeWithText("EUR").assertIsSelected()
    }
}
