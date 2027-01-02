package co.electriccoin.zcash.ui.screen.common

import android.content.ClipData
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightVM
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationVM
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port")
class EstimatedHeightCopyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun estimatedHeightCanBeTypedBackExactlyAsDisplayed() {
        val estimate = RestoreEstimationVM(RestoreEstimationArgs("fixture", 500_000L), mockk(), mockk())
        val manual = RestoreHeightVM(RestoreHeight("fixture"), mockk())
        var digits = ""
        compose.setContent {
            ZcashTheme {
                digits = estimate.state.value.blockHeightText.getValue()
                BlockHeightView(manual.state.collectAsState().value)
            }
        }
        val displayed = compose.runOnIdle { digits }
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput(displayed)
        compose.runOnIdle {
            assertEquals(500_000L, manual.state.value.blockHeight.innerState.birthdayHeight())
        }
    }

    @Test
    fun copyReplacesThePreviousClipWithPlainHeightDigits() {
        val context = RuntimeEnvironment.getApplication()
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("", "old value"))
        val vm = RestoreEstimationVM(
            RestoreEstimationArgs("synthetic", 2_500_000L), mockk(), CopyToClipboardUseCase(context)
        )
        compose.setContent { ZcashTheme { EstimatedBlockHeightView(vm.state.value) } }
        compose.onNodeWithText("Copy").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("2500000", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            clipboard.clearPrimaryClip()
        }
    }
}
