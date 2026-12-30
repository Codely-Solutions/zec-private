package co.electriccoin.zcash.ui.screen.swap.picker

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwapAssetPickerViewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun searchTracksTypingAndExternalChanges() {
        val query = mutableStateOf("")
        compose.setContent {
            ZcashTheme {
                SwapAssetPickerView(
                    SwapAssetPickerState(
                        title = stringRes("Select asset"),
                        search = TextFieldState(stringRes(query.value)) { query.value = it },
                        data = SwapAssetPickerDataState.Success(emptyList()),
                        onBack = {}
                    )
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("BTC")
        compose.onNodeWithText("BTC").assertIsDisplayed()
        compose.runOnIdle { query.value = "ZEC" }
        compose.onNodeWithText("ZEC").assertIsDisplayed()
    }
}
