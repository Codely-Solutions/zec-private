package co.electriccoin.zcash.ui.design.component

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfirmationSheetActionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun confirmationButtonsStopActingOnceTheDisplayedSheetStartsClosing() {
        var retries = 0
        var supportRequests = 0
        val state = ZashiConfirmationState.preview.copy(
            primaryAction = ButtonState(text = stringRes("Retry"), onClick = { retries++ }),
            secondaryAction = ButtonState(text = stringRes("Contact support"), onClick = { supportRequests++ }),
        )
        lateinit var sheet: SheetState
        lateinit var scope: CoroutineScope
        compose.setContent {
            sheet = rememberInScreenModalBottomSheetState()
            scope = rememberCoroutineScope()
            ZcashTheme { ZashiConfirmationBottomSheet(state, sheet) }
        }
        val retry = compose.onNodeWithText("Retry", ignoreCase = true).assertIsDisplayed()
        val support = compose.onNodeWithText("Contact support", ignoreCase = true).assertIsDisplayed()
        retry.performSemanticsAction(SemanticsActions.OnClick) { it() }
        support.performSemanticsAction(SemanticsActions.OnClick) { it() }

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { sheet.hide() } }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(SheetValue.Expanded, sheet.currentValue)
            assertEquals(SheetValue.Hidden, sheet.targetValue)
        }
        retry.performSemanticsAction(SemanticsActions.OnClick) { it() }
        support.performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(1, supportRequests)
        }
        compose.mainClock.autoAdvance = true
    }
}
