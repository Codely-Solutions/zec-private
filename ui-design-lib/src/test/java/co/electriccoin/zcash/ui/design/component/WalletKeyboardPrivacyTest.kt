package co.electriccoin.zcash.ui.design.component

import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.ImeAction
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletKeyboardPrivacyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun sharedFieldRequestsNoLearningAndRetainsTheChosenAction() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            ZcashTheme {
                ZashiTextField(
                    state = TextFieldState(value = stringRes("Private note"), onValueChange = {}),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    singleLine = true
                )
            }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        val info = EditorInfo()
        compose.runOnUiThread {
            assertNotNull(assertNotNull(view.findFocus()).onCreateInputConnection(info))
        }
        assertEquals(EditorInfo.IME_ACTION_DONE, info.imeOptions and EditorInfo.IME_MASK_ACTION)
        assertEquals(
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        )
    }
}
