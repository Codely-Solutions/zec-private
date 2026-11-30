package co.electriccoin.zcash.ui.screen.migration.setup

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.StringResource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationSetupViewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun selectedModeStaysCheckedWhileConfirmationDisablesBothOptions() {
        val state = mutableStateOf(
            MigrationSetupState(
                orchardBalance = StringResource.ByString("1 ZEC"),
                fiatBalance = null,
                isKeystone = false,
                mode = MigrationMode.IMMEDIATE,
                onModeChange = {},
                onFindOutMore = {},
                onConfirm = {},
                onBack = {},
            )
        )
        compose.setContent {
            ZcashTheme { MigrationSetupView(state.value) }
        }
        val immediate = compose.onNodeWithText(compose.activity.getString(DesignR.string.migrationSetup_immediateTitle))
        val automatic = compose.onNodeWithText(compose.activity.getString(DesignR.string.migrationSetup_automaticTitle))
        immediate.assertIsEnabled().assertIsSelected()
        automatic.assertIsEnabled().assertIsNotSelected()

        compose.runOnIdle { state.value = state.value.copy(isConfirming = true) }
        immediate.assertIsNotEnabled().assertIsSelected()
        automatic.assertIsNotEnabled().assertIsNotSelected()

        compose.runOnIdle { state.value = state.value.copy(mode = MigrationMode.AUTOMATIC) }
        immediate.assertIsNotEnabled().assertIsNotSelected()
        automatic.assertIsNotEnabled().assertIsSelected()
    }
}
