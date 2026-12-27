package co.electriccoin.zcash.ui.screen.balances.spendable

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.imageRes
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import co.electriccoin.zcash.ui.common.compose.BalancePrivacyIcon
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertTrue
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
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun balanceIconsContrastWhenTheWalletOverridesDayMode() {
        val icons = listOf(R.drawable.ic_balance_shield, R.drawable.ic_transparent_small)
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                Row {
                    icons.forEach { id ->
                        Box(Modifier.testTag(id.toString()).background(MaterialTheme.colorScheme.surface)) {
                            BalancePrivacyIcon(id)
                        }
                    }
                }
            }
        }
        icons.forEach { id ->
            val pixels = compose.onNodeWithTag(id.toString()).captureToImage().toPixelMap()
            val surface = pixels[0, 0].luminance()
            val ink = (0 until pixels.width).maxOf { x ->
                (0 until pixels.height).maxOf { y -> pixels[x, y].luminance() }
            }
            assertTrue((ink + 0.05f) / (surface + 0.05f) >= 3f)
        }
    }

    @Test
    fun hiddenBalancesDoNotRevealFundingStatusOrShieldingEligibility() {
        val visible = mutableStateOf(true)
        val row = SpendableBalanceRowState(
            stringRes("Post-quantum"), imageRes(R.drawable.ic_balance_shield), stringRes("57")
        )
        val state = SpendableBalanceState(
            stringRes("Balance"), stringRes("Pending funds"), listOf(row),
            SpendableBalanceShieldButtonState(Zatoshi(500_000), {}),
            ButtonState(text = stringRes("Dismiss"), onClick = {}), {}
        )
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(LocalBalancesAvailable provides visible.value) {
                    BottomSheetContent(state, PaddingValues())
                }
            }
        }
        compose.onNodeWithText("Post-quantum").assertIsDisplayed()
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("Post-quantum").assertDoesNotExist()
        compose.onNodeWithText("Pending funds").assertDoesNotExist()
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.smartBanner_content_shield_button)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.private_balance_hidden)).assertIsDisplayed()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("Pending funds").assertIsDisplayed()
    }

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
