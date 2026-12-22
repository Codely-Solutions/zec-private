package co.electriccoin.zcash.ui.screen.balances.spendable

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import androidx.compose.ui.test.assertIsNotEnabled
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.design.component.ButtonState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h850dp")
class SpendableBalanceViewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun busyWalletExplainsWhyTheShieldButtonIsDisabled() {
        var clicks = 0
        val state = SpendableBalanceState(
            title = stringRes("Spendable balance"),
            message = stringRes(R.string.private_shield_after_sync),
            rows = emptyList(),
            shieldButton = SpendableBalanceShieldButtonState(Zatoshi(100_000), { clicks++ }, isEnabled = false),
            positive = ButtonState(text = stringRes("Dismiss"), onClick = {}),
            onBack = {},
        )
        compose.setContent {
            ZcashTheme {
                BlankSurface {
                    BottomSheetContent(state, PaddingValues())
                }
            }
        }
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.private_shield_after_sync)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.smartBanner_content_shield_button))
            .assertIsDisplayed().assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(0, clicks) }
    }
}
