package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreTorSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val shown = mutableStateOf(true)
    private val restoring = mutableStateOf(false)
    private val useTor = mutableStateOf(false)
    private val reopenRequest = mutableStateOf(0L)
    private var dismissalRequested = false
    private var starts = 0
    private lateinit var sheet: SheetState
    private lateinit var scope: CoroutineScope

    @Test
    fun torChoiceExposesItsLabelRoleAndCurrentState() {
        install()
        val toggle = compose.onNode(
            hasText("Test transport option") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        )
        toggle.assertIsOff().performClick()
        toggle.assertIsOn()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).performClick()
        toggle.assertIsOn().assertIsNotEnabled()
    }

    @Test
    fun pendingRestoreRejectsDismissalAndLeavesControlsVisibleAfterFailure() {
        install()
        val restore = compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed()
        restore.performClick()
        val headerText = RuntimeEnvironment.getApplication().getString(R.string.torSettingsSheet_title)
        compose.onNodeWithText(headerText).performTouchInput {
            swipeDown(startY = centerY, endY = centerY + height * 4, durationMillis = 150)
        }
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(SheetValue.Expanded, sheet.currentValue)
            assertEquals(true, shown.value)
            restoring.value = false
        }
        restore.assertIsDisplayed()
    }

    @Test
    fun anIdleSheetMovingAwayCannotStartRestore() {
        install()
        val restore = compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { sheet.hide() } }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(SheetValue.Expanded, sheet.currentValue)
            assertEquals(SheetValue.Hidden, sheet.targetValue)
        }
        restore.performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.runOnIdle { assertEquals(0, starts) }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRejectedDismissalReopensTheOriginalSheet() {
        install(onBack = { dismissalRequested = true })
        val restore = compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed()
        compose.runOnIdle { scope.launch { sheet.hide() } }
        compose.runOnIdle {
            assertEquals(true, dismissalRequested)
            assertEquals(SheetValue.Hidden, sheet.currentValue)
            reopenRequest.value += 1
        }
        restore.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(SheetValue.Expanded, sheet.currentValue)
            assertEquals(1, starts)
        }
    }

    private fun install(onBack: () -> Unit = { if (!restoring.value) shown.value = false }) {
        compose.setContent {
            scope = rememberCoroutineScope()
            sheet = rememberRestoreTorSheetState { !restoring.value }
            ZcashTheme {
                RestoreTorView(
                    state = if (shown.value) {
                        RestoreTorState(
                            checkbox = CheckboxState(
                                title = stringRes("Test transport option"),
                                isChecked = useTor.value,
                                onClick = { useTor.value = !useTor.value },
                            ),
                            primary = ButtonState(text = stringRes("Restore"), isLoading = restoring.value, onClick = {
                                starts++
                                restoring.value = true
                            }),
                            secondary = ButtonState(text = stringRes("Cancel"), isEnabled = !restoring.value),
                            onBack = onBack,
                        )
                    } else {
                        null
                    },
                    sheet = sheet,
                    reopenRequest = reopenRequest.value,
                )
            }
        }
    }
}
