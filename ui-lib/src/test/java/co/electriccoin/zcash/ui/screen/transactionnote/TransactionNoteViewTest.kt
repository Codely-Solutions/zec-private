package co.electriccoin.zcash.ui.screen.transactionnote

import androidx.activity.ComponentActivity
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import kotlin.test.assertTrue
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactionnote.model.TransactionNoteState
import co.electriccoin.zcash.ui.screen.transactionnote.view.TransactionNoteView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
class TransactionNoteViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aRefusedDismissalReopensTheNoteEditor() {
        val original = TransactionNoteState(
            onBack = {}, title = stringRes("Transaction note"),
            note = TextFieldState(value = stringRes("Stored note"), isEnabled = true, onValueChange = {}),
            noteCharacters = stringRes("").withStyle(),
            primaryButton = null, secondaryButton = null, negative = null,
        )
        val state = mutableStateOf(original)
        var dismissals = 0
        lateinit var sheet: SheetState
        lateinit var scope: CoroutineScope
        compose.setContent {
            scope = rememberCoroutineScope()
            sheet = rememberScreenModalBottomSheetState()
            ZcashTheme {
                TransactionNoteView(state.value.copy(onBack = { dismissals++ }), sheetState = sheet)
            }
        }
        compose.onNodeWithText("Stored note").assertIsDisplayed()
        compose.runOnIdle { scope.launch { sheet.hide() } }
        compose.runOnIdle {
            assertEquals(SheetValue.Hidden, sheet.currentValue)
            assertEquals(1, dismissals)
            state.value = original.copy(reopenRequest = 1)
        }
        compose.onNodeWithText("Stored note").assertIsDisplayed()
        compose.runOnIdle { assertEquals(SheetValue.Expanded, sheet.currentValue) }
    }

    @Test
    fun autofocusWaitsForTheLoadedEditorAndRunsWhenItAppears() {
        val loading = TransactionNoteState(
            onBack = {}, title = stringRes("Transaction note"),
            note = TextFieldState(value = stringRes(""), isEnabled = false, onValueChange = {}),
            noteCharacters = stringRes("").withStyle(),
            primaryButton = null, secondaryButton = null, negative = null,
            loadMessage = stringRes("Loading note"),
        )
        val state = mutableStateOf(loading)
        var autofocus = 0
        var edited = ""
        compose.setContent {
            ZcashTheme { TransactionNoteView(state.value, onSheetOpen = {
                autofocus++
                it.requestFocus()
            }) }
        }
        compose.onNodeWithText("Loading note").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, autofocus) }
        compose.runOnIdle {
            state.value = loading.copy(
                loadMessage = null,
                noteCharacters = stringRes("11 characters").withStyle(),
                note = TextFieldState(stringRes("Stored note"), isEnabled = true) { edited = it },
            )
        }
        val field = compose.onNodeWithText("Stored note").assertIsDisplayed().assertIsFocused()
        val counter = compose.onNodeWithText("11 characters").assertIsDisplayed()
        assertTrue(field.getUnclippedBoundsInRoot().bottom < counter.getUnclippedBoundsInRoot().top)
        field.performTextReplacement("Updated note")
        compose.runOnIdle {
            assertEquals(1, autofocus)
            assertEquals("Updated note", edited)
        }
    }
}
