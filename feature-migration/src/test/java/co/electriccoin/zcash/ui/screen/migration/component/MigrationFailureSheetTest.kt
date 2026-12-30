package co.electriccoin.zcash.ui.screen.migration.component

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class MigrationFailureSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun terminalFailureOffersOnlyDismissal() {
        var dismissed = false
        val state = MigrationTransferFailureState(
            message = migrationFailureMessage(TransferResult.NetworkError(retryable = false)),
            onRetry = null,
            onDismiss = { dismissed = true },
        )
        compose.setContent { ZcashTheme { MigrationFailureBottomSheet(state) } }
        compose.onNodeWithText("Check your migration status", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Dismiss", ignoreCase = true).performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
