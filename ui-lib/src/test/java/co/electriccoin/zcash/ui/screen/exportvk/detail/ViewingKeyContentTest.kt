package co.electriccoin.zcash.ui.screen.exportvk.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKState
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKView
import org.robolectric.RuntimeEnvironment
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.spackle.AndroidApiVersion
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewingKeyContentTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun viewingKeyChoicesExplainDisclosureBeforeContinuing() {
        val context = RuntimeEnvironment.getApplication()
        compose.setContent { ZcashTheme { ExportVKView(ExportVKState.previewSelected) } }
        val incoming = context.getString(R.string.exportViewingKey_option_incoming_desc)
        val full = context.getString(R.string.exportViewingKey_option_full_desc)
        assertTrue("pagos" in incoming && "gastar" in full)
        compose.onNodeWithText(incoming).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(full).performScrollTo().assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun unblurredFallbackKeepsTheRevealHintOnADarkSurface() {
        mockkObject(AndroidApiVersion)
        try {
            every { AndroidApiVersion.isAtLeastS } returns false
            compose.setContent {
                ZcashTheme(appearanceMode = AppearanceMode.DARK) { ViewingKeyContent(VKDetailState.preview.content) }
            }
            compose.onNodeWithText("Reveal key").assertExists()
            val pixels = compose.onNodeWithContentDescription("Hidden viewing key").captureToImage().toPixelMap()
            val row = pixels.height / 2
            assertTrue(pixels[pixels.width / 4, row].luminance() < 0.2f)
        } finally {
            unmockkObject(AndroidApiVersion)
        }
    }

    @Test
    fun hidingDuringTabSwitchRemovesTheOutgoingKeyImmediately() {
        val visible = VKDetailState.previewRevealedKey.content
        val state = mutableStateOf(visible)
        compose.setContent { ZcashTheme { ViewingKeyContent(state.value) } }
        val key = compose.onNodeWithText(visible.data, useUnmergedTree = true)
        key.assertExists()
        compose.mainClock.autoAdvance = false
        state.value = VKDetailState.previewRevealedQr.content
        compose.mainClock.advanceTimeBy(48L)
        key.assertExists()
        state.value = VKDetailState.preview.content
        compose.mainClock.advanceTimeByFrame()
        key.assertDoesNotExist()
    }
}
