package co.electriccoin.zcash.ui.screen.exchangerate.picker

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class CurrencyPickerDismissalTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aRefusedDismissalKeepsTheCurrencyPickerVisible() {
        var previousRequests = 0
        var dismissalRequests = 0
        var close by mutableStateOf<() -> Unit>({ previousRequests++ })
        compose.setContent {
            ZcashTheme {
                CurrencyConversionPickerView(
                    CurrencyConversionPickerState.preview.copy(onBack = close)
                )
            }
        }
        val displayedCurrency = compose.onNodeWithText("USD")
        displayedCurrency.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, previousRequests)
            close = { dismissalRequests++ }
        }
        requestDismissal()

        compose.runOnIdle {
            assertEquals(0, previousRequests)
            assertEquals(1, dismissalRequests)
        }
        displayedCurrency.assertIsDisplayed()
    }

    @Test
    fun anApprovedDismissalLetsNavigationRemoveThePickerOnce() {
        var open by mutableStateOf(true)
        var dismissalRequests = 0
        compose.setContent {
            ZcashTheme {
                CurrencyConversionPickerView(
                    CurrencyConversionPickerState.preview.copy(onBack = {
                        dismissalRequests++
                        open = false
                    }).takeIf { open }
                )
            }
        }
        compose.onNodeWithText("USD").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissalRequests) }

        requestDismissal()

        compose.onNodeWithText("USD").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, dismissalRequests) }
    }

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

    private fun requestDismissal() {
        compose.onNodeWithContentDescription("Close sheet", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Back")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
    }
}
