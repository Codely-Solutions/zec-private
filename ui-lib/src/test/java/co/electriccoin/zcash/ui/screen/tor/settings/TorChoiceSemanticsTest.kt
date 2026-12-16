package co.electriccoin.zcash.ui.screen.tor.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class TorChoiceSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectionFollowsBothChoicesBeforeSaving() {
        val context = RuntimeEnvironment.getApplication()
        val saved = mutableListOf<Boolean>()
        val state = TorSettingsState(false, { saved += it }, {})
        compose.setContent { ZcashTheme { TorSettingsView(state) } }

        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val enable = compose.onNodeWithText(context.getString(R.string.torSetup_ccSheet_enable))
        val disable = compose.onNodeWithText(context.getString(R.string.currencyConversion_learnMoreOptionDisable))
        disable.assert(radio).assertIsSelected()
        enable.assert(radio).assertIsNotSelected().performClick()
        enable.assertIsSelected()
        disable.assertIsNotSelected().performClick()
        disable.assertIsSelected()
        enable.assertIsNotSelected()
        assertEquals(emptyList(), saved)
        enable.performClick()
        compose.onNodeWithText(context.getString(R.string.currencyConversion_saveBtn)).performClick()
        compose.runOnIdle { assertEquals(listOf(true), saved) }
    }
}
