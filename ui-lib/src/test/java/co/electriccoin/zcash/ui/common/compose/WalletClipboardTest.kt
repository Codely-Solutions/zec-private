package co.electriccoin.zcash.ui.common.compose

import android.content.ClipDescription
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletClipboardTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun selectingWalletTextMarksTheOutgoingClipSensitive() =
        runTest {
            lateinit var system: Clipboard
            compose.setContent {
                system = LocalClipboard.current
                CompositionLocalProvider(LocalClipboard provides walletClipboard()) {
                    SelectionContainer { Text("12345") }
                }
            }
            val value = compose.onNodeWithText("12345")
            value.performMouseInput { doubleClick() }
            value.performKeyInput {
                keyDown(Key.CtrlLeft)
                pressKey(Key.C)
                keyUp(Key.CtrlLeft)
            }
            compose.waitForIdle()
            val copied = assertNotNull(system.getClipEntry()).clipData
            assertEquals("12345", copied.getItemAt(0).text.toString())
            assertTrue(copied.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        }
}
