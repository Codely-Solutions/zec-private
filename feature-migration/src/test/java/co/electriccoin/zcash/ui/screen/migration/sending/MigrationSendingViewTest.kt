package co.electriccoin.zcash.ui.screen.migration.sending

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.component.MigrationFailureBottomSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationSendingViewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aTransferThatNeedsReviewOffersDismissWithoutRetry() {
        var dismissals = 0
        compose.setContent {
            ZcashTheme {
                MigrationFailureBottomSheet(
                    MigrationTransferFailureState(
                        message = stringRes(DesignR.string.migrationSending_authorizationLost),
                        onRetry = null,
                        onDismiss = { dismissals++ },
                    ),
                )
            }
        }
        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

        text(DesignR.string.migrationSending_authorizationLost).assertIsDisplayed()
        text(DesignR.string.migration_common_retry).assertDoesNotExist()
        text(DesignR.string.migration_common_dismiss).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }
}
