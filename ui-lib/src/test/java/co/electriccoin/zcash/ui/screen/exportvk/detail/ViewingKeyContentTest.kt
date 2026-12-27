package co.electriccoin.zcash.ui.screen.exportvk.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewingKeyContentTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hidingDuringTabSwitchRemovesTheOutgoingKeyImmediately() {
        val visible = VKDetailState.previewRevealedKey.content
        val state = mutableStateOf(visible)
        compose.setContent { ZcashTheme { ViewingKeyContent(state.value) } }
        val key = compose.onNodeWithText(visible.data, useUnmergedTree = true)
        key.assertExists()
        compose.mainClock.autoAdvance = false
        state.value = VKDetailState.previewRevealedQr.content
        compose.mainClock.advanceTimeBy(48L)
        key.assertExists()
        state.value = VKDetailState.preview.content
        compose.mainClock.advanceTimeByFrame()
        key.assertDoesNotExist()
    }
}
