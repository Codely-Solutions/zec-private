package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.material3.Text
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import cash.z.ecc.android.sdk.model.Zatoshi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PublicInputWarningRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun invalidPaymentDismissesThePromptWithoutConsent() {
        val warning = PublicInputWarning()
        val visit = ScreenVisit()
        val valid = MutableStateFlow(true)
        var approved: Boolean? = null
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                PublicInputPrompt(warning, visit)
                LaunchedEffect(Unit) { approved = warning.confirm(visit, Zatoshi(100), valid) }
            }
        }
        compose.onNodeWithText("Use public funds?").assertIsDisplayed()
        val stale = compose.runOnIdle { checkNotNull(warning.state.value) }
        compose.mainClock.autoAdvance = false
        valid.value = false
        compose.mainClock.advanceTimeBy(64L)
        compose.onNodeWithText("Use public funds?").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            stale.primaryAction.onClick()
            assertEquals(false, approved)
            assertEquals(null, warning.state.value)
        }
    }

    @Test
    fun showPublicInputDisclosureAndAllowCancellation() {
        val warning = PublicInputWarning()
        val visit = ScreenVisit()
        val visible = mutableStateOf(true)
        var approved: Boolean? = null
        compose.setContent {
            ZcashTheme(balancesAvailable = visible.value, appearanceMode = AppearanceMode.DARK) {
                if (!LocalBalancesAvailable.current) Text("Hidden")
                PublicInputPrompt(warning, visit)
                LaunchedEffect(Unit) { approved = warning.confirm(visit, Zatoshi(123456789)) }
            }
        }
        compose.onNodeWithText("Use public funds?").assertIsDisplayed()
        compose.onNodeWithText("1.23456789 ZEC", substring = true).assertIsDisplayed()
        compose.onNodeWithText("change", substring = true).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            visible.value = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Hidden").assertExists()
        compose.onNodeWithText("1.23456789", substring = true).assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Anyone can see", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Continue anyway").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, approved) }
    }
}
