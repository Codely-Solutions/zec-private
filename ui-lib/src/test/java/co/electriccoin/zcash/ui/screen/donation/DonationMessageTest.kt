package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h560dp")
class DonationMessageTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun hidingTheEditorKeepsTheAttachmentVisibleWithoutShowingItsContent() {
        val app = RuntimeEnvironment.getApplication()
        val draft = mutableStateOf(DonationViewState(memoState = MemoState.new("private fixture")))
        compose.setContent {
            ZcashTheme {
                DonationView(
                    state = draft.value,
                    onAmountChanged = {},
                    onMemoChanged = { draft.value = draft.value.copy(memoState = it) },
                    onToggleMemo = { draft.value = draft.value.copy(memoExpanded = !draft.value.memoExpanded) },
                    onReview = { error("unexpected review") },
                    onExternalAddresses = {},
                    onBack = {},
                )
            }
        }
        fun button(label: Int) = compose.onNodeWithText(app.getString(label)).performScrollTo().assertIsDisplayed()
        button(R.string.private_support_edit_message).performClick()
        compose.onNodeWithText("private fixture").assertExists()
        button(R.string.private_support_hide_message).performClick()
        compose.onNodeWithText("private fixture").assertDoesNotExist()
        button(R.string.private_support_edit_message)
        compose.onNodeWithText(app.getString(R.string.private_support_add_message)).assertDoesNotExist()
        compose.runOnIdle { draft.value = DonationViewState(memoState = MemoState.new("x".repeat(513))) }
        button(R.string.private_support_shorten_message)
        compose.runOnIdle { draft.value = DonationViewState(memoState = MemoState.TooLong("", 1024)) }
        button(R.string.private_support_replace_message)
        compose.runOnIdle { draft.value = DonationViewState() }
        button(R.string.private_support_add_message)
    }
}
