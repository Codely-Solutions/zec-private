package co.electriccoin.zcash.ui.screen.migration.component

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.R as DesignR
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.screen.common.LceErrorRenderer
import io.mockk.mockk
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
    fun interruptedSigningOffersBackWithoutReportingASend() {
        var closed = false
        val state = MigrationTransferFailureState(
            message = stringRes(DesignR.string.restartMigration_expired),
            onRetry = null,
            onDismiss = { closed = true },
        )
        compose.setContent { ZcashTheme { MigrationFailureBottomSheet(state, keystoneSigning = true) } }
        compose.onNodeWithText("Keystone signing stopped").assertIsDisplayed()
        compose.onNodeWithText("The plan or account changed", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Keystone signing stopped").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 600f)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(closed)
            closed = false
        }
        compose.onNodeWithText("Back", ignoreCase = true).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun missedExitKeepsProposalRetryVisibleAfterSwipe() {
        var dismissed = false
        var retried = false
        val error = ErrorMapperUseCase(mockk(), mockk()).mapToState(
            LceContent.Error(IllegalStateException(), { retried = true }, { dismissed = true }),
            title = stringRes("Proposal unavailable"),
        )
        compose.setContent { ZcashTheme { LceErrorRenderer(error, waitForDismissal = true) } }
        compose.onNodeWithText("Proposal unavailable").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 600f)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(dismissed) }
        compose.onNodeWithText("Proposal unavailable").assertIsDisplayed()
        compose.onNodeWithText("Try again", ignoreCase = true).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(retried) }
    }

    @Test
    fun uncertainPreparationOpensActivityWithoutResubmitting() {
        var dismissed = false
        var opened = false
        val state = MigrationTransferFailureState(
            message = migrationFailureMessage(TransferResult.NetworkError(retryable = false)),
            onRetry = null,
            checkActivity = { opened = true },
            onDismiss = { dismissed = true },
        )
        compose.setContent { ZcashTheme { MigrationFailureBottomSheet(state) } }
        compose.onNodeWithText("Payment unconfirmed").assertIsDisplayed()
        compose.onNodeWithText("Open Activity and let", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Open Activity").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened && !dismissed) }
        compose.onNodeWithText("Retry", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Dismiss", ignoreCase = true).performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
