package co.electriccoin.zcash.ui.screen.migration.complete

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class RemainingBalanceReviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewIsAvailableOnlyForUnlockedRemainders() {
        var reviews = 0
        val unlocked = MigrationCompleteState(
            totalTransferred = stringRes("1 ZEC"),
            remainingDust = stringRes("0.005 ZEC"),
            hasLockRecord = false,
            transfersProgress = stringRes("1/1"),
            duration = stringRes("1 minute"),
            onDone = {},
            onReviewRemainder = { reviews++ },
            isResidueOnly = true,
        )
        val state = mutableStateOf(unlocked)
        compose.setContent { ZcashTheme { MigrationCompleteView(state.value) } }
        val action = compose.onNodeWithText("Review remaining balance", ignoreCase = true)
        action.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, reviews)
            state.value = unlocked.copy(hasLockRecord = true)
        }
        action.assertDoesNotExist()
        compose.onNodeWithText("Previous Orchard lock").assertExists()
        compose.runOnIdle { state.value = unlocked.copy(remainingDust = null) }
        action.assertDoesNotExist()
    }
}
