package co.electriccoin.zcash.ui.screen.more

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.screen.ExternalUrl
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w320dp-h640dp")
class ReleaseHighlightsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun menuOpensTheInstalledHighlightsWithoutLeavingTheWallet() = checkHighlights(true)

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun spanishHighlightsAreReadable() = checkHighlights(true)

    @Test
    fun otherBuildsNeverAdvertiseAnOlderVersionsFeatures() = checkHighlights(false)

    private fun checkHighlights(matches: Boolean) {
        val resources = RuntimeEnvironment.getApplication().resources
        val code = resources.getInteger(R.integer.private_highlights_code).toLong()
        val installed = VersionInfoFixture.new(
            versionName = "1.2.3 (456)",
            versionCode = if (matches) code else code + 1,
        )
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = MoreVM(mockk { every { this@mockk() } returns installed }, router)
        val action = vm.state.value.items.single { it.title == stringRes(R.string.settings_whats_new) }
        compose.setContent {
            ZcashTheme {
                if (vm.showingHighlights) ReleaseHighlights(vm.installed, vm::closeHighlights, vm::openHistory)
            }
        }
        compose.runOnIdle { action.onClick?.invoke() }
        compose.onNodeWithText(resources.getString(R.string.private_release_title, "1.2.3")).assertIsDisplayed()
        val entries = resources.getStringArray(R.array.private_release_highlights)
        assertTrue(entries.isNotEmpty())
        for (text in entries) {
            if ("CSV" in text) {
                val menu = resources.getString(R.string.settings_advanced)
                val export = resources.getString(R.string.taxExport_taxFile)
                assertTrue("$menu → $export" in text)
            }
            val node = compose.onNodeWithText(text)
            if (matches) node.performScrollTo().assertIsDisplayed() else node.assertDoesNotExist()
        }
        if (!matches) compose.onNodeWithText(resources.getString(R.string.private_release_fallback)).assertExists()
        verify { router wasNot Called }
        compose.onNodeWithText(resources.getString(R.string.private_release_history)).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(vm.showingHighlights) }
        verify(exactly = 1) { router.forward(ExternalUrl("https://github.com/Codely-Solutions/zec-private/releases")) }
    }
}
