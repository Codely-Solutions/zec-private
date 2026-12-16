package co.electriccoin.zcash.ui.screen.migration.privacy

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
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
@Config(sdk = [34])
class MigrationPrivacySheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun torChoiceExposesItsLabelRoleAndCurrentState() {
        val useTor = mutableStateOf(true)
        compose.setContent {
            ZcashTheme {
                MigrationPrivacyView(
                    MigrationPrivacyState(
                        body = stringRes("Choose the migration connection."),
                        checkbox = CheckboxState(
                            title = stringRes("Use migration Tor"),
                            isChecked = useTor.value,
                            onClick = { useTor.value = !useTor.value },
                        ),
                        onConfirm = {},
                        onBack = {},
                    )
                )
            }
        }
        val toggle = compose.onNode(
            hasText("Use migration Tor") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        )
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
    }
}
