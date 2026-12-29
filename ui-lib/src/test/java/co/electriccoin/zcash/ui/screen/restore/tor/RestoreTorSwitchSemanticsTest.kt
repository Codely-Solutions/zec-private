package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class RestoreTorSwitchSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun announcesTheCurrentChoiceAndDisablesChangesDuringRestore() {
        val useTor = mutableStateOf(false)
        val restoring = mutableStateOf(false)
        compose.setContent {
            ZcashTheme {
                RestoreTorView(
                    RestoreTorState(
                        blockHeight = 3_200_000L,
                        checkbox = CheckboxState(
                            title = stringRes(R.string.torSettingsSheet_title),
                            subtitle = stringRes(R.string.torSettingsSheet_desc),
                            isChecked = useTor.value,
                            onClick = { useTor.value = !useTor.value },
                        ),
                        primary = ButtonState(
                            text = stringRes("Restore"),
                            isLoading = restoring.value,
                            onClick = { restoring.value = true },
                        ),
                        secondary = ButtonState(text = stringRes("Cancel"), onClick = {}),
                        onBack = {},
                    )
                )
            }
        }
        val toggle = compose.onNode(
            hasText("Use Tor during and after recovery.", substring = true) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        )
        toggle.assertIsOff().performClick()
        toggle.assertIsOn()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).performClick()
        toggle.assertIsOn().assertIsNotEnabled()
    }
}
