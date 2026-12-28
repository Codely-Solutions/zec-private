package co.electriccoin.zcash.ui.screen.more

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.screen.about.AboutArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreMenuTest {
    @Test
    fun tintedMenuSymbolsLeaveRoomForTheSharedCircleBackground() {
        val app = RuntimeEnvironment.getApplication()
        val menu = MoreVM(mockk { every { this@mockk() } returns VersionInfoFixture.new() }, mockk())
        for (row in menu.state.value.items) {
            val icon = (row.bigIcon as ImageResource.ByDrawable).resource
            val drawable = checkNotNull(app.getDrawable(icon)).mutate()
            val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
            drawable.setTint(Color.WHITE)
            drawable.setBounds(0, 0, 40, 40)
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(1600)
            bitmap.getPixels(pixels, 0, 40, 0, 0, 40, 40)
            val visible = pixels.count { Color.alpha(it) > 0 }
            assertTrue(visible in 1 until pixels.size / 2, app.resources.getResourceEntryName(icon))
        }
    }

    @Test
    fun settingsKeepAllActionsAndOpenTheGiftScannerWithoutAnIntermediateMenu() {
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = MoreVM(mockk { every { this@mockk() } returns VersionInfoFixture.new() }, router)
        val items = vm.state.value.items
        val expected = listOf(
            R.string.settings_addressBook, R.string.integrations_redeemGift, R.string.currencyConversion_title,
            R.string.settings_theme, R.string.settings_advanced, R.string.settings_whats_new,
            R.string.private_support_title, R.string.settings_about,
        )
        assertEquals(expected.map { stringRes(it) }.toSet(), items.map { it.title }.toSet())
        items.single { it.title == stringRes(R.string.integrations_redeemGift) }.onClick?.invoke()
        verify(exactly = 1) { router.replace(ScanGiftCardArgs()) }
        items.single { it.title == stringRes(R.string.settings_about) }.onClick?.invoke()
        verify(exactly = 1) { router.forward(AboutArgs) }
    }
}
