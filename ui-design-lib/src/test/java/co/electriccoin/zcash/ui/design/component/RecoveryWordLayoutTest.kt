package co.electriccoin.zcash.ui.design.component

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecoveryWordLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theFullWordRemainsReadableWithLargeText() {
        val revealed = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                ZcashTheme {
                    ZashiSeedText(
                        state = SeedTextState("demo demo mushroom", revealed.value),
                        modifier = Modifier.width(272.dp).verticalScroll(rememberScrollState())
                    )
                }
            }
        }
        val word = compose.onNodeWithText("mushroom")
        word.assertDoesNotExist()
        compose.runOnIdle { revealed.value = true }
        val layouts = mutableListOf<TextLayoutResult>()
        word.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(layouts) }
        val layout = layouts.single()
        // Compose can report width overflow for a short line in a wider paragraph.
        // Check the character bounds and the visible end of the text.
        assertFalse(layout.didOverflowHeight)
        assertTrue(layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) == "mushroom".length)
        for (index in "mushroom".indices) {
            val glyph = layout.getBoundingBox(index)
            assertTrue(
                glyph.left >= 0 && glyph.right <= layout.size.width && glyph.width > 0,
                "Character $index at $glyph exceeds width ${layout.size.width}"
            )
        }
        compose.runOnIdle { revealed.value = false }
        word.assertDoesNotExist()
    }
}
