package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.common.compose.assertNoAutofill
import co.electriccoin.zcash.ui.design.component.SeedTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordInnerTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordTextFieldState
import co.electriccoin.zcash.ui.design.component.ZashiSeedTextField
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
class RestoreWordLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun numberedInputsReflowWithoutLosingFocusOrChangingWordOrder() {
        val scale = mutableStateOf(1f)
        val words = SeedTextFieldState(List(24) {
            SeedWordTextFieldState(SeedWordInnerTextFieldState("wideword"), false) {}
        })
        compose.setContent {
            ZcashTheme(appearanceMode = co.electriccoin.zcash.ui.design.theme.AppearanceMode.DARK) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                    ZashiSeedTextField(
                        state = words,
                        modifier = Modifier.width(320.dp).verticalScroll(rememberScrollState()),
                        wordModifier = { Modifier.testTag("input-$it") },
                    )
                }
            }
        }
        fun word(position: Int) = compose.onNodeWithTag("input-${position - 1}")
        fun checkWidth(position: Int, minimum: Int) {
            val bounds = word(position).getUnclippedBoundsInRoot()
            check(bounds.right - bounds.left >= minimum.dp) { "Input $position had bounds $bounds" }
        }
        word(10).performScrollTo().performClick().assertIsFocused()
        word(10).fetchSemanticsNode().config.assertNoAutofill()
        checkWidth(10, 144)
        compose.runOnIdle { scale.value = 1.5f }
        word(10).assertIsFocused()
        checkWidth(10, 216)
        word(10).performImeAction()
        word(11).assertIsFocused()
        word(24).performScrollTo().performClick().assertIsFocused()
        checkWidth(24, 216)
    }
}
