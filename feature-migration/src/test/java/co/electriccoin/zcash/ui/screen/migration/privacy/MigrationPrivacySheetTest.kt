package co.electriccoin.zcash.ui.screen.migration.privacy

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import io.mockk.mockk
import io.mockk.verify
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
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
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = MigrationPrivacyVM(MigrationPrivacyArgs(MigrationMode.IMMEDIATE, "owner"), router)
        compose.setContent {
            ZcashTheme {
                MigrationPrivacyView(vm.state.collectAsState().value)
            }
        }
        val toggle = compose.onNode(
            hasText("Enable Tor Protection") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        )
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        compose.onNode(hasText("Continue without Tor", ignoreCase = true)).performClick()
        compose.waitForIdle()
        verify { router.forward(MigrationReviewArgs(MigrationMode.IMMEDIATE, "owner", false)) }
    }
}
