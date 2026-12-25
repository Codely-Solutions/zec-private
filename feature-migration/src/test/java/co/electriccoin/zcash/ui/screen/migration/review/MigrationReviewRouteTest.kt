package co.electriccoin.zcash.ui.screen.migration.review

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class MigrationReviewRouteTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewShowsTheConnectionAndKeystoneSigningSteps() {
        val immediate = MigrationReviewState(
            mode = MigrationMode.IMMEDIATE,
            totalAmount = stringRes("1 ZEC"),
            estimatedDuration = stringRes("1 hour"),
            transfers = emptyList(),
            fee = stringRes("0.0001 ZEC"),
            requireTor = true,
            isKeystone = true,
            onConfirm = {},
            onBack = {},
        )
        val state = mutableStateOf(immediate)
        compose.setContent { ZcashTheme { MigrationReviewView(state.value) } }
        compose.onNodeWithText("Tor required").performScrollTo().assertExists()
        compose.runOnIdle { state.value = immediate.copy(requireTor = false) }
        compose.onNodeWithText("Wallet setting").assertExists()
        compose.onNodeWithText("Tor required").assertDoesNotExist()
        compose.runOnIdle { state.value = immediate.copy(mode = MigrationMode.AUTOMATIC, requireTor = null) }
        compose.onNodeWithText("Sign with Keystone", substring = true).assertExists()
        compose.onNodeWithText("Approve once", substring = true).assertDoesNotExist()
    }
}
