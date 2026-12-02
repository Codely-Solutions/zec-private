package co.electriccoin.zcash.ui.screen.migration.torfailure

import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTorFailureViewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theFailureOffersLiveProgressWithoutADirectSendAction() {
        var returns = 0
        compose.setContent {
            ZcashTheme {
                MigrationTorFailureView(
                    MigrationTorFailureState(onReturnToProgress = { returns++ }, onBack = {}),
                )
            }
        }
        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

        text(DesignR.string.migrationTorFailure_title).assertIsDisplayed()
        text(DesignR.string.migrationTorFailure_body).assertIsDisplayed()
        text(DesignR.string.migration_common_continueWithoutTor).assertDoesNotExist()
        text(DesignR.string.migrationTorFailure_returnToProgress).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, returns) }
    }
}
